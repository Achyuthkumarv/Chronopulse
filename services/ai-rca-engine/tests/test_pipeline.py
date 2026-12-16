import json
import uuid

import httpx

from app.control_api import ChronoPulseClient
from app.notifier import Notifier
from app.pipeline import RcaPipeline
from app.rca_agent import RcaAgent
from tests.conftest import make_alert, valid_report


def chronopulse_transport(run_id: str, *, down: bool = False, webhook: list | None = None) -> httpx.MockTransport:
    """The server, the stream processor and a webhook, answered in-process."""

    def handle(request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if request.url.host == "hooks.example":
            webhook.append(json.loads(request.content))
            return httpx.Response(200, text="ok")
        if down:
            return httpx.Response(503)
        if path == f"/api/v1/runs/{run_id}":
            return httpx.Response(
                200,
                json={
                    "status": "FAILED",
                    "failureReason": "Dead-lettered: fail_always",
                    "tasks": [
                        {
                            "stepKey": "fail_always",
                            "status": "DEAD_LETTER",
                            "attemptCount": 4,
                            "maxRetries": 3,
                            "lastError": "Ledger reconciliation failed",
                            "workerId": "laptop-1",
                        }
                    ],
                    "sharedContext": {"extract": {"records": 3}},
                },
            )
        if path == "/api/v1/workflows/demo-failing":
            return httpx.Response(
                200,
                json={
                    "ownerService": "demo-service",
                    "callbackBaseUrl": "http://localhost:8081",
                    "steps": [{"stepKey": "fail_always", "dependsOn": ["extract"]}],
                },
            )
        if path == "/api/v1/metrics/demo-failing/fail_always":
            return httpx.Response(200, json={"attempts": 20, "failures": 20, "deadLetters": 5, "failureRate": 1.0})
        return httpx.Response(404)

    return httpx.MockTransport(handle)


def pipeline_for(incident_service, settings, claude_client, transport, webhook_url=None) -> RcaPipeline:
    http = httpx.AsyncClient(transport=transport)
    return RcaPipeline(
        incident_service,
        ChronoPulseClient(http, "http://server:8080", "http://telemetry:8082"),
        RcaAgent(claude_client, settings),
        Notifier(http, webhook_url),
    )


async def test_two_alerts_one_analysis_one_report(incident_service, settings, claude_client, fake_claude):
    run_id = uuid.uuid4()
    webhook: list = []
    pipeline = pipeline_for(
        incident_service,
        settings,
        claude_client,
        chronopulse_transport(str(run_id), webhook=webhook),
        "https://hooks.example/T1",
    )
    fake_claude.reply_report(valid_report())

    first = await pipeline.handle_message(make_alert(run_id=run_id).model_dump_json(by_alias=True).encode())
    await pipeline.handle_message(make_alert(run_id=run_id).model_dump_json(by_alias=True).encode())
    assert pipeline.queue.qsize() == 1

    incident = await pipeline.analyse(pipeline.queue.get_nowait())

    assert incident.occurrences == 2
    assert incident.rca_status == "DONE"
    assert incident.report["category"] == "DEPENDENCY_DOWN"
    prompt = fake_claude.requests[0]["body"]["messages"][0]["content"]
    assert '"records": 3' in prompt, "the run's shared context reached the prompt"
    assert '"deadLetters": 5' in prompt, "the step metrics reached the prompt"
    assert '"owner_service": "demo-service"' in prompt
    assert first.created
    assert [m["text"].splitlines()[0] for m in webhook] == [
        "*ChronoPulse: new incident* `demo-failing/fail_always`",
        "*ChronoPulse incident* `demo-failing/fail_always` (2 failures)",
    ]


async def test_missing_context_does_not_stop_the_analysis(incident_service, settings, claude_client, fake_claude):
    pipeline = pipeline_for(incident_service, settings, claude_client, chronopulse_transport("x", down=True))
    fake_claude.reply_report(valid_report(category="UNKNOWN", confidence=0.2))
    outcome = await pipeline.on_alert(make_alert())

    incident = await pipeline.analyse(outcome.incident_id)

    assert incident.rca_status == "DONE"
    prompt = fake_claude.requests[0]["body"]["messages"][0]["content"]
    assert "## Most recent failed run\nnot available" in prompt


async def test_unreadable_messages_are_skipped(incident_service, settings):
    pipeline = pipeline_for(incident_service, settings, None, chronopulse_transport("x"))

    assert await pipeline.handle_message(b"{not json") is None
    assert pipeline.queue.empty()


async def test_unfinished_analyses_are_queued_again_after_a_restart(incident_service, settings):
    pipeline = pipeline_for(incident_service, settings, None, chronopulse_transport("x"))
    await pipeline.on_alert(make_alert())

    restarted = pipeline_for(incident_service, settings, None, chronopulse_transport("x"))

    assert await restarted.requeue_pending() == 1
