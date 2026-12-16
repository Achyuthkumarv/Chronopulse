"""Alerts in, analysed incidents out.

Recording an alert is fast (one database transaction), so the Kafka consumer does it inline.
Analysing is slow (a model call of tens of seconds), so it goes through a queue to a worker task:
a slow analysis never holds up consumption, and the consumer group never sees this instance as
stuck.
"""

import asyncio
import logging

from pydantic import ValidationError

from app.control_api import ChronoPulseClient
from app.db import Incident
from app.incidents import AlertOutcome, IncidentService, as_utc, to_view
from app.notifier import Notifier
from app.rca_agent import RcaAgent, RcaContext
from app.schemas import AnomalyAlert

log = logging.getLogger(__name__)


class RcaPipeline:
    def __init__(self, incidents: IncidentService, chronopulse: ChronoPulseClient, agent: RcaAgent, notifier: Notifier):
        self.incidents = incidents
        self.chronopulse = chronopulse
        self.agent = agent
        self.notifier = notifier
        self.queue: asyncio.Queue[str] = asyncio.Queue()

    async def handle_message(self, payload: bytes) -> AlertOutcome | None:
        """One Kafka record. An unreadable one is logged and skipped: retrying cannot fix it."""
        try:
            alert = AnomalyAlert.model_validate_json(payload)
        except ValidationError as error:
            log.error("Skipping an unreadable alert: %s", error)
            return None
        return await self.on_alert(alert)

    async def on_alert(self, alert: AnomalyAlert) -> AlertOutcome:
        outcome = await self.incidents.record_alert(alert)
        if outcome.created:
            opened = await self.incidents.get(outcome.incident_id)
            if opened is not None:
                await self.notifier.incident_opened(to_view(opened))
        if outcome.needs_rca:
            self.queue.put_nowait(outcome.incident_id)
        return outcome

    async def enqueue(self, incident_id: str) -> Incident | None:
        incident = await self.incidents.mark_pending(incident_id)
        if incident is not None:
            self.queue.put_nowait(incident_id)
        return incident

    async def requeue_pending(self) -> int:
        """After a restart: analyses that were queued but not finished are queued again."""
        ids = await self.incidents.pending_ids()
        for incident_id in ids:
            self.queue.put_nowait(incident_id)
        return len(ids)

    async def run_worker(self) -> None:
        while True:
            incident_id = await self.queue.get()
            try:
                await self.analyse(incident_id)
            except Exception:
                log.exception("Analysis of incident %s failed unexpectedly", incident_id)
            finally:
                self.queue.task_done()

    async def analyse(self, incident_id: str) -> Incident | None:
        incident = await self.incidents.get(incident_id)
        if incident is None:
            return None
        outcome = await self.agent.analyse(await self.build_context(incident))
        saved = await self.incidents.save_outcome(incident_id, outcome)
        log.info(
            "Incident %s analysed: %s%s", incident_id, outcome.status, f" ({outcome.error})" if outcome.error else ""
        )
        if saved is not None:
            await self.notifier.analysis_finished(to_view(saved))
        return saved

    async def build_context(self, incident: Incident) -> RcaContext:
        alert = incident.latest_alert
        event = alert.get("sampleEvent", {})
        run_id = event.get("workflowRunId")
        run = await self.chronopulse.run(run_id) if run_id else None
        workflow = await self.chronopulse.workflow(incident.workflow_name)
        metrics = (
            await self.chronopulse.step_metrics(incident.workflow_name, incident.step_key)
            if incident.step_key
            else None
        )
        prior = await self.incidents.prior_with_reports(incident.workflow_name, incident.id)
        return RcaContext(
            incident={
                "workflow": incident.workflow_name,
                "step": incident.step_key,
                "exception_type": incident.exception_type,
                "error_message": incident.sample_error,
                "stack_trace": incident.sample_trace,
                "occurrences": incident.occurrences,
                "first_seen": as_utc(incident.first_seen),
                "last_seen": as_utc(incident.last_seen),
                "alert_types": incident.alert_types,
                "affected_steps": incident.affected_steps,
            },
            alert={
                "type": alert.get("type"),
                "window_seconds": alert.get("windowSeconds"),
                "attempts_in_window": alert.get("attempts"),
                "failures_in_window": alert.get("failures"),
                "failure_rate": alert.get("failureRate"),
                "event_type": event.get("eventType"),
                "attempt": event.get("attempt"),
                "duration_ms": event.get("durationMs"),
            },
            run=run,
            workflow=workflow,
            metrics=metrics,
            prior_incidents=[
                {
                    "last_seen": as_utc(p.last_seen),
                    "status": p.status,
                    "occurrences": p.occurrences,
                    "category": p.report.get("category"),
                    "probable_cause": p.report.get("probable_cause"),
                }
                for p in prior
            ],
        )
