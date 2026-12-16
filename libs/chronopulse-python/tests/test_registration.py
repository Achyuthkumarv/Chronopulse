import json

import httpx
import pytest
from conftest import make_chrono
from fastapi import FastAPI
from fastapi.testclient import TestClient


def declare_report(chrono):
    @chrono.task(workflow="py-report", step="render", depends_on=["gather"], max_retries=1, timeout_ms=5000)
    def render(ctx):
        return {}

    @chrono.task(workflow="py-report", step="gather", cron="0 0 2 * * *", timezone="Asia/Kolkata", overlap="SKIP")
    def gather(ctx):
        return {}


def test_the_registration_body_matches_the_java_starter(chrono):
    declare_report(chrono)

    assert chrono.registration_requests() == [
        {
            "workflowName": "py-report",
            "ownerService": "report-service",
            "callbackBaseUrl": "http://reports:8083",
            "cronExpression": "0 0 2 * * *",
            "timezone": "Asia/Kolkata",
            "maxRetries": None,
            "overlap": "SKIP",
            "steps": [  # sorted by key, so the content is the same on every start
                {
                    "stepKey": "gather",
                    "dependsOn": [],
                    "executionMode": "HTTP_CALLBACK",
                    "targetEndpoint": "/chronopulse/execute",
                    "maxRetries": 3,
                    "timeoutMs": 30000,
                },
                {
                    "stepKey": "render",
                    "dependsOn": ["gather"],
                    "executionMode": "HTTP_CALLBACK",
                    "targetEndpoint": "/chronopulse/execute",
                    "maxRetries": 1,
                    "timeoutMs": 5000,
                },
            ],
        }
    ]


def server(answers: list):
    """A fake scheduler: each POST gets the next answer (an int status, or an exception to raise)."""
    sent = []

    def handle(request: httpx.Request) -> httpx.Response:
        sent.append((request.url.path, json.loads(request.content)))
        answer = answers.pop(0)
        if isinstance(answer, Exception):
            raise answer
        body = {"workflowName": "py-report", "version": 1, "created": True, "cronOverridden": False}
        return httpx.Response(answer, json=body if answer < 300 else {"detail": "nope"})

    return httpx.MockTransport(handle), sent


async def test_registration_retries_until_the_server_answers():
    transport, sent = server([httpx.ConnectError("refused"), 503, 201])
    chrono = make_chrono(http_transport=transport)
    declare_report(chrono)

    answers = await chrono.register_all()

    assert [a["version"] for a in answers] == [1]
    assert len(sent) == 3
    assert {path for path, _ in sent} == {"/api/v1/workflows/register"}


async def test_a_rejected_definition_is_not_resent():
    transport, sent = server([422])
    chrono = make_chrono(http_transport=transport)
    declare_report(chrono)

    assert await chrono.register_all() == []
    assert len(sent) == 1


def test_the_lifespan_registers_in_the_background():
    transport, sent = server([201])
    chrono = make_chrono(http_transport=transport)
    declare_report(chrono)
    app = FastAPI(lifespan=chrono.lifespan)

    with TestClient(app):
        pass

    assert [body["workflowName"] for _, body in sent] == ["py-report"]


def test_declaration_mistakes_stop_the_service_at_startup(chrono):
    @chrono.task(workflow="py-report", step="render", depends_on=["gahter"])
    def render():
        return {}

    @chrono.task(workflow="py-report", step="gather", cron="0 0 2 * * *")
    def gather():
        return {}

    @chrono.task(workflow="py-report", step="mail", cron="0 0 3 * * *")
    def mail():
        return {}

    with pytest.raises(RuntimeError) as failure, TestClient(FastAPI(lifespan=chrono.lifespan)):
        pass
    assert "depends on unknown step 'gahter'" in str(failure.value)
    assert "different crons" in str(failure.value)


def test_obvious_mistakes_fail_at_the_decorator(chrono):
    @chrono.task(workflow="py-report", step="gather")
    def gather():
        return {}

    with pytest.raises(ValueError, match="declared twice"):
        chrono.task(workflow="py-report", step="gather")(lambda: {})
    with pytest.raises(ValueError, match="kebab-case"):
        chrono.task(workflow="Py_Report", step="x")(lambda: {})
    with pytest.raises(ValueError, match="overlap"):
        chrono.task(workflow="py-report", step="y", overlap="NEVER")(lambda: {})
    with pytest.raises(ValueError, match="max_retries"):
        chrono.task(workflow="py-report", step="z", max_retries=21)(lambda: {})
    with pytest.raises(TypeError, match="one TaskContext"):
        chrono.task(workflow="py-report", step="w")(lambda a, b: {})
