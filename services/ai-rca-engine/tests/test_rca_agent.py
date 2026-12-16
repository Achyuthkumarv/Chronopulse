import anthropic
import pytest

from app.rca_agent import FALLBACK_BETA, SYSTEM_PROMPT, RcaAgent, RcaContext, build_user_prompt
from tests.conftest import valid_report


def context() -> RcaContext:
    return RcaContext(
        incident={
            "workflow": "demo-failing",
            "step": "fail_always",
            "exception_type": "java.lang.IllegalStateException",
            "stack_trace": "java.lang.IllegalStateException: ... (ledger-service:8080)",
            "occurrences": 6,
        },
        alert={"type": "DEAD_LETTER", "attempts_in_window": 20, "failures_in_window": 20, "attempt": 4},
        run={
            "status": "FAILED",
            "failureReason": "Dead-lettered: fail_always",
            "tasks": [
                {
                    "stepKey": "extract",
                    "status": "COMPLETED",
                    "attemptCount": 1,
                    "maxRetries": 3,
                    "workerId": "laptop-1",
                },
                {
                    "stepKey": "fail_always",
                    "status": "DEAD_LETTER",
                    "attemptCount": 4,
                    "maxRetries": 3,
                    "lastError": "Ledger reconciliation failed",
                    "workerId": "laptop-1",
                },
                {
                    "stepKey": "report",
                    "status": "DEAD_LETTER",
                    "attemptCount": 1,
                    "maxRetries": 0,
                    "lastError": "Lease expired on the final attempt: worker laptop-1-3fa9c2b1 stopped reporting",
                },
            ],
            "sharedContext": {"extract": {"records": 3, "batch": "2026-11-23"}},
        },
        metrics={"attempts": 20, "failures": 20, "deadLetters": 5, "failureRate": 1.0},
    )


async def test_sends_one_structured_output_request_with_fallbacks_and_parses_the_report(
    fake_claude, claude_client, settings
):
    fake_claude.reply_report(valid_report())

    outcome = await RcaAgent(claude_client, settings).analyse(context())

    assert outcome.status == "DONE"
    assert outcome.report.category == "DEPENDENCY_DOWN"
    assert outcome.report.confidence == 0.86
    assert outcome.model == "claude-opus-5-5"
    assert not outcome.fallback_used
    request = fake_claude.requests[0]
    body = request["body"]
    assert request["path"] == "/v1/messages"
    assert FALLBACK_BETA in request["headers"]["anthropic-beta"]
    assert body["model"] == "claude-opus-5-5"
    assert body["fallbacks"] == "default"
    assert body["output_config"]["effort"] == "high"
    assert body["output_config"]["format"]["type"] == "json_schema"
    assert set(body["output_config"]["format"]["schema"]["properties"]) == {
        "summary",
        "probable_cause",
        "category",
        "confidence",
        "evidence",
        "remediation",
    }
    assert "thinking" not in body, "adaptive thinking is the model's default; it cannot be switched off"
    assert body["system"][0]["text"] == SYSTEM_PROMPT
    assert body["system"][0]["cache_control"] == {"type": "ephemeral"}
    assert not any(key in body for key in ("temperature", "top_p", "top_k"))


def test_the_prompt_carries_the_evidence_and_leaves_out_host_names():
    prompt = build_user_prompt(context())

    assert '"records": 3' in prompt and '"batch": "2026-11-23"' in prompt
    assert '"attempts": 4' in prompt and '"failure_reason": "Dead-lettered: fail_always"' in prompt
    assert '"failureRate": 1.0' in prompt
    assert "## Workflow definition\nnot available" in prompt
    assert "laptop-1" not in prompt, "worker ids name machines and explain nothing"
    assert "worker <worker> stopped reporting" in prompt, "even inside an error message"
    assert build_user_prompt(context()) == prompt, "same context, same bytes"


async def test_a_refusal_that_survives_the_fallback_is_recorded_as_refused(fake_claude, claude_client, settings):
    fake_claude.reply_refusal(category="cyber")

    outcome = await RcaAgent(claude_client, settings).analyse(context())

    assert outcome.status == "REFUSED"
    assert outcome.report is None
    assert "cyber" in outcome.error


async def test_records_which_model_answered_after_a_fallback(fake_claude, claude_client, settings):
    fake_claude.reply_report(valid_report(), model="claude-opus-4-8", fallback_from="claude-opus-5-5")

    outcome = await RcaAgent(claude_client, settings).analyse(context())

    assert outcome.status == "DONE"
    assert outcome.fallback_used
    assert outcome.model == "claude-opus-4-8"


async def test_a_report_that_breaks_a_constraint_is_retried_once_with_the_problem_named(
    fake_claude, claude_client, settings
):
    fake_claude.reply_report(valid_report(confidence=1.7))
    fake_claude.reply_report(valid_report())

    outcome = await RcaAgent(claude_client, settings).analyse(context())

    assert outcome.status == "DONE"
    assert len(fake_claude.requests) == 2
    retry_prompt = fake_claude.requests[1]["body"]["messages"][0]["content"]
    assert "rejected" in retry_prompt and "confidence" in retry_prompt


async def test_a_cut_off_report_is_a_failure(fake_claude, claude_client, settings):
    fake_claude.reply_report(valid_report(), stop_reason="max_tokens")

    outcome = await RcaAgent(claude_client, settings).analyse(context())

    assert outcome.status == "FAILED"
    assert "max_tokens" in outcome.error


@pytest.mark.parametrize(
    ("status", "error_type", "expected"),
    [
        (401, "authentication_error", "credentials"),
        (429, "rate_limit_error", "Rate limited"),
        (500, "api_error", "error 500"),
    ],
)
async def test_api_errors_become_failed_outcomes(fake_claude, claude_client, settings, status, error_type, expected):
    fake_claude.reply_error(status, error_type, "simulated")

    outcome = await RcaAgent(claude_client, settings).analyse(context())

    assert outcome.status == "FAILED"
    assert expected in outcome.error


async def test_without_credentials_the_analysis_is_skipped_with_a_hint(fake_claude, settings, monkeypatch):
    for variable in ("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN"):
        monkeypatch.delenv(variable, raising=False)
    client = anthropic.AsyncAnthropic(base_url=fake_claude.url, max_retries=0)

    outcome = await RcaAgent(client, settings).analyse(context())

    assert outcome.status == "SKIPPED"
    assert "ANTHROPIC_API_KEY" in outcome.error
    assert fake_claude.requests == [], "nothing was sent"


async def test_switched_off_means_skipped(settings):
    outcome = await RcaAgent(None, settings).analyse(context())

    assert outcome.status == "SKIPPED"
