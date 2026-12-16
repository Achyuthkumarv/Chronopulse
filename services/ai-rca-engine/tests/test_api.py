import anthropic
import httpx
import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from tests.conftest import make_alert


def client_for(settings) -> TestClient:
    no_network = httpx.AsyncClient(transport=httpx.MockTransport(lambda request: httpx.Response(503)))
    return TestClient(create_app(settings, anthropic_client=None, http_client=no_network))


def test_incident_endpoints(settings):
    with client_for(settings) as client:
        pipeline = client.app.state.services.pipeline
        outcome = client.portal.call(pipeline.on_alert, make_alert())
        client.portal.call(pipeline.on_alert, make_alert())

        incidents = client.get("/incidents").json()
        assert len(incidents) == 1
        assert incidents[0]["occurrences"] == 2
        assert incidents[0]["exception_type"] == "java.lang.IllegalStateException"

        detail = client.get(f"/incidents/{outcome.incident_id}").json()
        assert detail["workflow_name"] == "demo-failing"
        assert "<uuid>" in detail["sample_trace"]

        prompt = client.get(f"/incidents/{outcome.incident_id}/prompt").json()
        assert prompt["system"].startswith("You analyse failures in ChronoPulse")
        assert "fail_always" in prompt["user"]

        assert client.post(f"/incidents/{outcome.incident_id}/rca").status_code == 202

        resolved = client.post(f"/incidents/{outcome.incident_id}/resolve").json()
        assert resolved["status"] == "RESOLVED"
        assert client.get("/incidents").json() == []
        assert len(client.get("/incidents?status=RESOLVED").json()) == 1


def test_unknown_incidents_are_404(settings):
    with client_for(settings) as client:
        assert client.get("/incidents/nope").status_code == 404
        assert client.post("/incidents/nope/rca").status_code == 404
        assert client.post("/incidents/nope/resolve").status_code == 404


def test_health_reports_the_consumer_and_the_model(settings):
    with client_for(settings) as client:
        health = client.get("/healthz").json()

    assert health["status"] == "ok"
    assert health["consumer"]["enabled"] is False
    assert health["rca"] == {
        "llmEnabled": False,
        "llmReason": "disabled",
        "model": "claude-opus-5-5",
        "effort": "high",
        "queued": 0,
    }


def _health_with(settings, anthropic_client) -> dict:
    no_network = httpx.AsyncClient(transport=httpx.MockTransport(lambda request: httpx.Response(503)))
    app = create_app(settings, anthropic_client=anthropic_client, http_client=no_network)
    with TestClient(app) as client:
        return client.get("/healthz").json()["rca"]


@pytest.fixture
def no_credentials(monkeypatch):
    for variable in ("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_PROFILE"):
        monkeypatch.delenv(variable, raising=False)


async def test_a_client_without_credentials_is_reported_as_off(settings, no_credentials, monkeypatch):
    monkeypatch.setenv("ANTHROPIC_BASE_URL", "http://localhost:1")  # a proxy alone is not enough
    client = anthropic.AsyncAnthropic(max_retries=0)

    rca = _health_with(settings, client)

    assert rca["llmEnabled"] is False
    assert rca["llmReason"] == "no credentials"
    await client.close()


async def test_a_client_with_a_key_is_reported_as_on(settings, no_credentials):
    client = anthropic.AsyncAnthropic(api_key="test-key", max_retries=0)

    rca = _health_with(settings, client)

    assert rca["llmEnabled"] is True
    assert rca["llmReason"] is None
    await client.close()
