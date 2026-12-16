import asyncio

from conftest import client_for, dispatch_body, signed_headers
from pydantic import BaseModel

from chronopulse_client import TaskContext


class Summary(BaseModel):
    rows: int
    title: str


def test_a_step_gets_its_input_and_upstream_outputs_and_returns_its_output(chrono):
    seen = {}

    @chrono.task(workflow="py-report", step="render", depends_on=["gather"])
    def render(ctx: TaskContext) -> dict:
        seen.update(run=ctx.workflow_run_id, task=ctx.task_id, token=ctx.fencing_token, input=ctx.input)
        return {"pages": ctx.upstream("gather")["rows"] // 10}

    body = dispatch_body("py-report", "render", step_input={"day": "2026-12-16"}, shared={"gather": {"rows": 42}})
    response = client_for(chrono).post("/chronopulse/execute", content=body, headers=signed_headers(body))

    assert response.status_code == 200
    assert response.json() == {"success": True, "output": {"pages": 4}, "errorMessage": None, "stackTrace": None}
    assert seen == {"run": "run-1", "task": "task-1", "token": 7, "input": {"day": "2026-12-16"}}


def test_async_steps_and_non_dict_results_work_too(chrono):
    @chrono.task(workflow="py-report", step="model")
    async def model() -> Summary:
        await asyncio.sleep(0)
        return Summary(rows=3, title="daily")

    @chrono.task(workflow="py-report", step="count")
    def count():
        return 5

    @chrono.task(workflow="py-report", step="nothing")
    def nothing():
        return None

    client = client_for(chrono)
    for step, output in [("model", {"rows": 3, "title": "daily"}), ("count", {"value": 5}), ("nothing", {})]:
        body = dispatch_body("py-report", step)
        response = client.post("/chronopulse/execute", content=body, headers=signed_headers(body))
        assert response.json()["output"] == output, step


def test_an_exception_is_a_failed_attempt_with_message_and_traceback(chrono):
    @chrono.task(workflow="py-report", step="gather")
    def gather(ctx):
        raise ConnectionError("warehouse db refused the connection")

    body = dispatch_body("py-report", "gather")
    response = client_for(chrono).post("/chronopulse/execute", content=body, headers=signed_headers(body))

    assert response.status_code == 200  # the step ran and failed: the server retries it
    result = response.json()
    assert result["success"] is False
    assert result["errorMessage"] == "ConnectionError: warehouse db refused the connection"
    assert "Traceback (most recent call last)" in result["stackTrace"]
    assert "in gather" in result["stackTrace"]


def test_a_missing_upstream_output_fails_with_a_clear_message(chrono):
    @chrono.task(workflow="py-report", step="render", depends_on=["gather"])
    def render(ctx):
        return ctx.upstream("gather")

    body = dispatch_body("py-report", "render")
    result = client_for(chrono).post("/chronopulse/execute", content=body, headers=signed_headers(body)).json()

    assert result["errorMessage"] == (
        "MissingUpstreamError: Step 'render' needs the output of 'gather', which is not in the shared context"
    )


def test_a_bad_or_missing_signature_is_401_and_runs_nothing(chrono):
    ran = []

    @chrono.task(workflow="py-report", step="gather")
    def gather():
        ran.append(True)

    client = client_for(chrono)
    body = dispatch_body("py-report", "gather")
    wrong_secret = signed_headers(body, secret="wrong")
    assert client.post("/chronopulse/execute", content=body, headers=wrong_secret).status_code == 401
    assert client.post("/chronopulse/execute", content=body).status_code == 401
    stale = signed_headers(body, timestamp=1797854400 - 600)
    assert client.post("/chronopulse/execute", content=body, headers=stale).status_code == 401
    tampered = dispatch_body("py-report", "gather", step_input={"evil": True})
    assert client.post("/chronopulse/execute", content=tampered, headers=signed_headers(body)).status_code == 401
    assert ran == []


def test_an_unknown_step_is_404(chrono):
    @chrono.task(workflow="py-report", step="gather")
    def gather():
        return {}

    body = dispatch_body("py-report", "publish")
    response = client_for(chrono).post("/chronopulse/execute", content=body, headers=signed_headers(body))

    assert response.status_code == 404
    assert response.json()["errorMessage"] == "No @chrono.task for workflow 'py-report' step 'publish'"
