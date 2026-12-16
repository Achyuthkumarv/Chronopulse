"""Groups alerts into incidents: one incident per root cause, however many alerts it produces."""

import logging
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta

from sqlalchemy import select
from sqlalchemy.ext.asyncio import async_sessionmaker

from app import normalizer
from app.config import Settings
from app.db import Incident, ProcessedAlert, utcnow
from app.schemas import AnomalyAlert, IncidentView, RcaReport

log = logging.getLogger(__name__)

MAX_RUN_IDS = 20


@dataclass(frozen=True)
class AlertOutcome:
    incident_id: str | None  # None when the alert was a redelivery and changed nothing
    created: bool
    matched_by: str | None  # "fingerprint", "similarity", or None for a new incident
    needs_rca: bool


class IncidentService:
    def __init__(self, sessions: async_sessionmaker, settings: Settings):
        self._sessions = sessions
        self._settings = settings

    async def record_alert(self, alert: AnomalyAlert) -> AlertOutcome:
        """Attaches the alert to the open incident with the same cause, or opens a new one.

        Matching runs in two passes: the exact fingerprint (same exception types, same top frames),
        then TF-IDF similarity for traces that differ only a little (an extra frame, a reworded
        message). The alert id is recorded in the same transaction, so a redelivered alert is a no-op.
        """
        event = alert.sample_event
        signature = normalizer.signature(event.stack_trace, event.error_message)
        now = utcnow()
        step = f"{alert.workflow_name}/{alert.step_key}"
        run_id = str(event.workflow_run_id) if event.workflow_run_id else None

        async with self._sessions.begin() as session:
            if await session.get(ProcessedAlert, str(alert.alert_id)) is not None:
                log.info("Alert %s was already processed; ignoring the redelivery", alert.alert_id)
                return AlertOutcome(None, False, None, False)
            session.add(ProcessedAlert(alert_id=str(alert.alert_id)))

            cutoff = now - timedelta(hours=self._settings.open_incident_window_hours)
            candidates = list(
                (
                    await session.scalars(
                        select(Incident)
                        .where(Incident.status == "OPEN", Incident.last_seen >= cutoff)
                        .order_by(Incident.last_seen.desc())
                    )
                ).all()
            )
            match, matched_by = self._match(signature, candidates)

            if match is None:
                incident = Incident(
                    fingerprint=signature.fingerprint,
                    exception_type=signature.exception_type,
                    workflow_name=alert.workflow_name,
                    step_key=alert.step_key,
                    affected_steps=[step],
                    first_seen=now,
                    last_seen=now,
                    occurrences=1,
                    alert_types={alert.type: 1},
                    run_ids=[run_id] if run_id else [],
                    sample_error=normalizer.scrub(event.error_message) if event.error_message else None,
                    sample_trace=signature.text,
                    latest_alert=alert.model_dump(mode="json", by_alias=True),
                    rca_status="PENDING",
                )
                session.add(incident)
                await session.flush()
                log.info(
                    "New incident %s for %s: %s", incident.id, step, signature.exception_type or signature.text[:80]
                )
                return AlertOutcome(incident.id, True, None, True)

            # Replace JSON values rather than mutating them, so SQLAlchemy sees the change.
            match.occurrences += 1
            match.last_seen = now
            match.alert_types = {**match.alert_types, alert.type: match.alert_types.get(alert.type, 0) + 1}
            if step not in match.affected_steps:
                match.affected_steps = [*match.affected_steps, step]
            if run_id and run_id not in match.run_ids:
                match.run_ids = [*match.run_ids, run_id][-MAX_RUN_IDS:]
            match.latest_alert = alert.model_dump(mode="json", by_alias=True)

            # Analyse again when the last attempt failed, or once the incident has clearly grown.
            needs_rca = match.rca_status != "PENDING" and (
                match.rca_status == "FAILED" or match.occurrences == self._settings.rerun_rca_at_occurrences
            )
            if needs_rca:
                match.rca_status = "PENDING"
            log.info("Alert attached to incident %s by %s (%d occurrences)", match.id, matched_by, match.occurrences)
            return AlertOutcome(match.id, False, matched_by, needs_rca)

    def _match(self, signature: normalizer.Signature, candidates: list[Incident]) -> tuple[Incident | None, str | None]:
        for incident in candidates:
            if incident.fingerprint == signature.fingerprint:
                return incident, "fingerprint"
        if not candidates:
            return None, None
        scores = normalizer.similarities(signature.text, [i.sample_trace for i in candidates])
        best = max(range(len(scores)), key=scores.__getitem__)
        if scores[best] >= self._settings.similarity_threshold:
            return candidates[best], "similarity"
        return None, None

    async def get(self, incident_id: str) -> Incident | None:
        async with self._sessions() as session:
            return await session.get(Incident, incident_id)

    async def find(self, status: str | None, limit: int) -> list[Incident]:
        query = select(Incident).order_by(Incident.last_seen.desc()).limit(limit)
        if status:
            query = query.where(Incident.status == status)
        async with self._sessions() as session:
            return list((await session.scalars(query)).all())

    async def prior_with_reports(self, workflow_name: str, exclude_id: str, limit: int = 3) -> list[Incident]:
        async with self._sessions() as session:
            return list(
                (
                    await session.scalars(
                        select(Incident)
                        .where(
                            Incident.workflow_name == workflow_name,
                            Incident.id != exclude_id,
                            Incident.report.is_not(None),
                        )
                        .order_by(Incident.last_seen.desc())
                        .limit(limit)
                    )
                ).all()
            )

    async def pending_ids(self) -> list[str]:
        async with self._sessions() as session:
            return list((await session.scalars(select(Incident.id).where(Incident.rca_status == "PENDING"))).all())

    async def mark_pending(self, incident_id: str) -> Incident | None:
        async with self._sessions.begin() as session:
            incident = await session.get(Incident, incident_id)
            if incident is not None:
                incident.rca_status = "PENDING"
            return incident

    async def save_outcome(self, incident_id: str, outcome) -> Incident | None:
        async with self._sessions.begin() as session:
            incident = await session.get(Incident, incident_id)
            if incident is None:
                return None
            incident.rca_status = outcome.status
            incident.rca_runs += 1
            incident.rca_model = outcome.model
            incident.rca_error = outcome.error
            if outcome.report is not None:
                incident.report = outcome.report.model_dump(mode="json")
                incident.rca_generated_at = utcnow()
            return incident

    async def resolve(self, incident_id: str) -> Incident | None:
        async with self._sessions.begin() as session:
            incident = await session.get(Incident, incident_id)
            if incident is not None:
                incident.status = "RESOLVED"
            return incident


def as_utc(value: datetime | None) -> datetime | None:
    """SQLite hands datetimes back without a zone; every stored value is UTC."""
    if value is None or value.tzinfo is not None:
        return value
    return value.replace(tzinfo=UTC)


def to_view(incident: Incident) -> IncidentView:
    return IncidentView(
        id=incident.id,
        status=incident.status,
        fingerprint=incident.fingerprint,
        exception_type=incident.exception_type,
        workflow_name=incident.workflow_name,
        step_key=incident.step_key,
        affected_steps=incident.affected_steps,
        first_seen=as_utc(incident.first_seen),
        last_seen=as_utc(incident.last_seen),
        occurrences=incident.occurrences,
        alert_types=incident.alert_types,
        run_ids=incident.run_ids,
        sample_error=incident.sample_error,
        sample_trace=incident.sample_trace,
        rca_status=incident.rca_status,
        rca_runs=incident.rca_runs,
        rca_model=incident.rca_model,
        rca_error=incident.rca_error,
        rca_generated_at=as_utc(incident.rca_generated_at),
        report=RcaReport.model_validate(incident.report) if incident.report else None,
    )
