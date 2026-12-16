"""HTTP API: incidents and their reports."""

from fastapi import APIRouter, HTTPException, Request, status

from app.incidents import to_view
from app.rca_agent import SYSTEM_PROMPT, build_user_prompt
from app.schemas import IncidentView

router = APIRouter()


def _services(request: Request):
    return request.app.state.services


@router.get("/healthz")
async def health(request: Request) -> dict:
    services = _services(request)
    consumer = services.consumer_state
    return {
        "status": "ok",
        "consumer": {
            "enabled": services.settings.consume_alerts,
            "running": consumer.running,
            "lastMessageAt": consumer.last_message_at,
            "lastError": consumer.last_error,
        },
        "rca": {
            "llmEnabled": services.agent.enabled,
            "llmReason": services.agent.off_reason,
            "model": services.settings.model,
            "effort": services.settings.effort,
            "queued": services.pipeline.queue.qsize(),
        },
    }


@router.get("/incidents", response_model=list[IncidentView])
async def list_incidents(request: Request, status: str | None = "OPEN", limit: int = 50):
    incidents = await _services(request).incidents.find(status, min(limit, 200))
    return [to_view(i) for i in incidents]


@router.get("/incidents/{incident_id}", response_model=IncidentView)
async def get_incident(request: Request, incident_id: str):
    return to_view(await _require(request, incident_id))


@router.get("/incidents/{incident_id}/prompt")
async def preview_prompt(request: Request, incident_id: str) -> dict:
    """The exact request text the next analysis of this incident would send to Claude."""
    incident = await _require(request, incident_id)
    context = await _services(request).pipeline.build_context(incident)
    return {"system": SYSTEM_PROMPT, "user": build_user_prompt(context)}


@router.post("/incidents/{incident_id}/rca", response_model=IncidentView, status_code=status.HTTP_202_ACCEPTED)
async def rerun_analysis(request: Request, incident_id: str):
    incident = await _services(request).pipeline.enqueue(incident_id)
    if incident is None:
        raise HTTPException(status_code=404, detail=f"Incident {incident_id} does not exist")
    return to_view(incident)


@router.post("/incidents/{incident_id}/resolve", response_model=IncidentView)
async def resolve(request: Request, incident_id: str):
    incident = await _services(request).incidents.resolve(incident_id)
    if incident is None:
        raise HTTPException(status_code=404, detail=f"Incident {incident_id} does not exist")
    return to_view(incident)


async def _require(request: Request, incident_id: str):
    incident = await _services(request).incidents.get(incident_id)
    if incident is None:
        raise HTTPException(status_code=404, detail=f"Incident {incident_id} does not exist")
    return incident
