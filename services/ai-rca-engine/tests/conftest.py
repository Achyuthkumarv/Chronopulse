import uuid
from datetime import UTC, datetime

import anthropic
import pytest

from app.config import Settings
from app.db import create_engine, create_schema, session_factory
from app.incidents import IncidentService
from app.schemas import AnomalyAlert
from tests.fake_claude import FakeClaude

LEDGER_TRACE = """\
java.lang.IllegalStateException: Ledger reconciliation failed for run {run}: Connection refused (ledger-service:8080)
\tat com.chronopulse.demo.DemoFailingWorkflow.failAlways(DemoFailingWorkflow.java:29)
\tat com.chronopulse.demo.DemoFailingWorkflow$$Lambda/0x{lam}.apply(Unknown Source)
\tat java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)
\tat java.base/java.lang.reflect.Method.invoke(Method.java:580)
\tat com.chronopulse.starter.registry.TaskHandler.invoke(TaskHandler.java:23)
\tat com.chronopulse.starter.registry.TaskInvoker.invoke(TaskInvoker.java:26)
\tat com.chronopulse.starter.web.ChronoExecutionEndpoint.handle(ChronoExecutionEndpoint.java:70)
Caused by: java.net.ConnectException: Connection refused (ledger-service:8080) at {ts} on [pool-{pool}-thread-7] obj@{hash}
\tat java.base/sun.nio.ch.Net.connect0(Native Method)
\t... 42 more
"""


def ledger_trace() -> str:
    """The same failure every time, with different run ids, timestamps, hash codes and threads."""
    return LEDGER_TRACE.format(
        run=uuid.uuid4(),
        lam=uuid.uuid4().hex[:12],
        ts=datetime.now(UTC).isoformat(),
        pool=uuid.uuid4().int % 9,
        hash=uuid.uuid4().hex[:8],
    )


def make_alert(
    *,
    workflow: str = "demo-failing",
    step: str = "fail_always",
    trace: str | None = None,
    error: str = "Ledger reconciliation failed: Connection refused (ledger-service:8080)",
    alert_type: str = "DEAD_LETTER",
    run_id: uuid.UUID | None = None,
) -> AnomalyAlert:
    now = datetime.now(UTC)
    return AnomalyAlert.model_validate(
        {
            "alertId": str(uuid.uuid4()),
            "type": alert_type,
            "workflowName": workflow,
            "stepKey": step,
            "windowSeconds": 60,
            "attempts": 8,
            "failures": 8,
            "failureRate": 1.0,
            "timestamp": now.isoformat(),
            "sampleEvent": {
                "eventId": str(uuid.uuid4()),
                "eventType": "TASK_DEAD_LETTER",
                "workflowName": workflow,
                "workflowRunId": str(run_id or uuid.uuid4()),
                "taskId": str(uuid.uuid4()),
                "stepKey": step,
                "attempt": 4,
                "durationMs": 12,
                "errorMessage": error,
                "stackTrace": ledger_trace() if trace is None else trace,
                "workerId": "laptop-1234abcd",
                "status": "DEAD_LETTER",
                "timestamp": now.isoformat(),
            },
        }
    )


@pytest.fixture
def settings(tmp_path) -> Settings:
    return Settings(
        database_url=f"sqlite+aiosqlite:///{tmp_path}/rca.db", consume_alerts=False, webhook_url=None, llm_max_retries=0
    )


@pytest.fixture
async def incident_service(settings):
    engine = create_engine(settings.database_url)
    await create_schema(engine)
    yield IncidentService(session_factory(engine), settings)
    await engine.dispose()


@pytest.fixture
def fake_claude():
    fake = FakeClaude().start()
    yield fake
    fake.stop()


@pytest.fixture
async def claude_client(fake_claude):
    client = anthropic.AsyncAnthropic(api_key="test-key", base_url=fake_claude.url, max_retries=0, timeout=10)
    yield client
    await client.close()


def valid_report(**overrides) -> dict:
    report = {
        "summary": "fail_always in demo-failing dead-letters because ledger-service refuses connections.",
        "probable_cause": "ledger-service:8080 is down or not listening.",
        "category": "DEPENDENCY_DOWN",
        "confidence": 0.86,
        "evidence": [
            {"statement": "ConnectException: Connection refused (ledger-service:8080)", "source": "stack_trace"}
        ],
        "remediation": ["Check that ledger-service is running and listening on 8080.", "Re-run the workflow."],
    }
    return {**report, **overrides}
