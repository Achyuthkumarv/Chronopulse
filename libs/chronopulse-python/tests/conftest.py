import json

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from chronopulse_client import ChronoPulse, signing

SECRET = "test-secret"
NOW = 1797854400


def make_chrono(**kwargs) -> ChronoPulse:
    return ChronoPulse(
        server_url="http://scheduler:8080",
        callback_base_url="http://reports:8083",
        hmac_secret=SECRET,
        owner_service="report-service",
        clock=lambda: NOW,
        registration_retry_seconds=0,
        **kwargs,
    )


def dispatch_body(workflow: str, step: str, step_input=None, shared=None) -> bytes:
    return json.dumps(
        {
            "workflowRunId": "run-1",
            "taskId": "task-1",
            "workflowName": workflow,
            "stepKey": step,
            "fencingToken": 7,
            "stepInput": step_input or {},
            "sharedContext": shared or {},
        }
    ).encode()


def signed_headers(body: bytes, timestamp: int = NOW, secret: str = SECRET) -> dict[str, str]:
    return {
        signing.TIMESTAMP_HEADER: str(timestamp),
        signing.SIGNATURE_HEADER: signing.sign(secret, timestamp, body),
        "Content-Type": "application/json",
    }


@pytest.fixture
def chrono() -> ChronoPulse:
    return make_chrono()


def client_for(chrono: ChronoPulse) -> TestClient:
    """The app without its lifespan, so no registration is attempted."""
    app = FastAPI()
    app.include_router(chrono.router())
    return TestClient(app)
