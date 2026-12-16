"""Posts to a Slack-compatible incoming webhook. Optional and best effort.

Two messages per incident, so an operator hears about a failure even when Claude is off:

1. when the incident opens: which step fails, the error, how often, since when;
2. when its analysis ends: the report if it is DONE, otherwise why there is none
   (SKIPPED, FAILED or REFUSED).

Further alerts on an open incident post nothing: they only raise its count.
"""

import logging

import httpx

from app.schemas import IncidentView

log = logging.getLogger(__name__)

FINAL_STATUSES = frozenset({"DONE", "SKIPPED", "FAILED", "REFUSED"})


class Notifier:
    def __init__(self, http: httpx.AsyncClient, webhook_url: str | None):
        self._http = http
        self._url = webhook_url

    async def incident_opened(self, incident: IncidentView) -> None:
        text = (
            f"*ChronoPulse: new incident* `{_where(incident)}`\n"
            f"*Error:* {incident.sample_error or incident.exception_type or 'no error message'}\n"
            f"{incident.occurrences} failure(s) since {incident.first_seen:%Y-%m-%d %H:%M} UTC. "
            f"Analysis follows."
        )
        await self._post(incident, text)

    async def analysis_finished(self, incident: IncidentView) -> None:
        if incident.rca_status not in FINAL_STATUSES:
            return
        report = incident.report
        if incident.rca_status == "DONE" and report is not None:
            text = (
                f"*ChronoPulse incident* `{_where(incident)}` ({incident.occurrences} failures)\n"
                f"{report.summary}\n"
                f"*Probable cause* ({report.category}, confidence {report.confidence:.0%}): "
                f"{report.probable_cause}\n"
                f"*First step:* {report.remediation[0] if report.remediation else 'n/a'}"
            )
        else:
            text = (
                f"*ChronoPulse incident* `{_where(incident)}` ({incident.occurrences} failures)\n"
                f"No analysis ({incident.rca_status}): {incident.rca_error or 'no reason given'}"
            )
        await self._post(incident, text)

    async def _post(self, incident: IncidentView, text: str) -> None:
        if not self._url:
            return
        try:
            response = await self._http.post(self._url, json={"text": text})
            response.raise_for_status()
        except httpx.HTTPError as error:
            log.warning("Webhook for incident %s failed: %s", incident.id, error)


def _where(incident: IncidentView) -> str:
    return f"{incident.workflow_name}/{incident.step_key}" if incident.step_key else incident.workflow_name
