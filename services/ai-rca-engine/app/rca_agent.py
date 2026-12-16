"""Root-cause analysis with Claude: turns an incident and its context into a structured report.

One request per analysis, through the Anthropic SDK's structured-output helper: the response is
held to the JSON schema of RcaReport and handed back as a validated Pydantic object.

Defaults (all overridable with RCA_* settings):
- model claude-opus-5-5 with effort "high": root-cause analysis is reasoning-heavy and rare (once
  per incident, not per event), so quality matters more than the few cents per call.
- adaptive thinking, which is always on for this model; effort is the only depth control.
- server-side refusal fallback (fallbacks="default"): if a safety classifier declines a benign
  request, the API re-runs it on the model Anthropic recommends for that case instead of returning
  the refusal. A refusal that survives the fallback is recorded as REFUSED.
"""

import json
import logging
from dataclasses import dataclass, field
from typing import Any

import anthropic
from pydantic import ValidationError

from app import normalizer
from app.config import Settings
from app.schemas import RcaReport

log = logging.getLogger(__name__)

FALLBACK_BETA = "server-side-fallback-2026-07-01"
MAX_SHARED_CONTEXT_CHARS = 4096
MAX_ERROR_CHARS = 1000

SYSTEM_PROMPT = """\
You analyse failures in ChronoPulse, a distributed workflow scheduler, for the on-call engineer \
who owns the failing service.

You receive one incident: a group of failures of a workflow step that share a root cause. With it \
come the alert that triggered this analysis, the most recent failed run (every step's status and \
attempts, and the outputs earlier steps produced, called the shared context), the workflow \
definition (steps, dependencies, and which endpoint runs each step), the step's metrics for the \
last hour, and earlier incidents of the same workflow. Any of these can be missing if it could \
not be fetched. Stack traces are normalised: ids, timestamps and memory addresses are replaced \
with placeholders such as <uuid>.

Write a root-cause report:
- summary: what is failing and its impact, in one or two plain sentences.
- probable_cause: the most likely root cause, as specific as the data allows (name the \
dependency, input value, setting or code location).
- category: DEPENDENCY_DOWN (a downstream service or resource is unreachable or failing), \
BAD_INPUT (data from the trigger or an earlier step is invalid), TIMEOUT (the step runs out of \
time), BUG (a defect in the step's own code), CONFIG (wrong configuration or credentials), or \
UNKNOWN.
- confidence: 0 to 1, how strongly the data supports probable_cause.
- evidence: observations from the data that support the cause, each naming its source, such as \
stack_trace, error_message, run.tasks.<step>, shared_context.<step>, metrics or workflow.steps.
- remediation: concrete steps for the engineer, most urgent first, including how to confirm the \
cause.

Only state what the data supports. When it is not enough to tell, say so in probable_cause, \
choose UNKNOWN or the closest category, and keep confidence low."""

RETRY_NOTE = """

Your previous report was rejected because it did not satisfy the report schema:
{problems}
Write the report again, satisfying every field's constraints."""


@dataclass
class RcaContext:
    """Everything the analysis may use. Built by the pipeline; any part but `incident` may be None."""

    incident: dict[str, Any]
    alert: dict[str, Any]
    run: dict[str, Any] | None = None
    workflow: dict[str, Any] | None = None
    metrics: dict[str, Any] | None = None
    prior_incidents: list[dict[str, Any]] = field(default_factory=list)


@dataclass
class RcaOutcome:
    status: str  # DONE | FAILED | REFUSED | SKIPPED
    report: RcaReport | None = None
    model: str | None = None
    error: str | None = None
    fallback_used: bool = False
    input_tokens: int | None = None
    output_tokens: int | None = None


def build_user_prompt(context: RcaContext) -> str:
    """The request text: one section per kind of context, as JSON with sorted keys, so the same
    context always produces the same bytes (stable for tests and for prompt caching)."""
    sections = [
        ("Incident", context.incident),
        ("Alert that triggered this analysis", context.alert),
        ("Most recent failed run", _shape_run(context.run)),
        ("Workflow definition", _shape_workflow(context.workflow)),
        ("Step metrics, last 60 minutes", _shape_metrics(context.metrics)),
        ("Earlier incidents of this workflow", context.prior_incidents or None),
    ]
    parts = ["Analyse this incident."]
    for title, value in sections:
        body = (
            "not available"
            if value is None
            else "```json\n" + json.dumps(value, indent=2, sort_keys=True, default=str) + "\n```"
        )
        parts.append(f"## {title}\n{body}")
    return "\n\n".join(parts)


def _shape_run(run: dict[str, Any] | None) -> dict[str, Any] | None:
    """Keeps what explains a failure; drops worker ids (host names) and per-task timestamps."""
    if run is None:
        return None
    return {
        "status": run.get("status"),
        "failure_reason": _scrubbed(run.get("failureReason")),
        "tasks": [
            {
                "step": task.get("stepKey"),
                "status": task.get("status"),
                "depends_on": task.get("dependsOn"),
                "attempts": task.get("attemptCount"),
                "max_retries": task.get("maxRetries"),
                "last_error": _cut(_scrubbed(task.get("lastError")), MAX_ERROR_CHARS),
            }
            for task in run.get("tasks", [])
        ],
        "shared_context": {key: _cut_json(value) for key, value in (run.get("sharedContext") or {}).items()},
    }


def _scrubbed(text: str | None) -> str | None:
    """Errors from the control plane can name a worker (a host name): mask it like the alert's own."""
    return normalizer.scrub(text) if text else None


def _shape_workflow(workflow: dict[str, Any] | None) -> dict[str, Any] | None:
    if workflow is None:
        return None
    return {
        "owner_service": workflow.get("ownerService"),
        "callback_base_url": workflow.get("callbackBaseUrl"),
        "cron": workflow.get("cronExpression"),
        "max_retries": workflow.get("maxRetries"),
        "steps": workflow.get("steps"),
    }


def _shape_metrics(metrics: dict[str, Any] | None) -> dict[str, Any] | None:
    if metrics is None:
        return None
    return {
        key: metrics.get(key)
        for key in ("minutes", "attempts", "failures", "deadLetters", "failureRate", "avgDurationMs", "maxDurationMs")
    }


def _cut(text: str | None, limit: int) -> str | None:
    if text is None or len(text) <= limit:
        return text
    return text[:limit] + "... [truncated]"


def _cut_json(value: Any) -> Any:
    """Each step's output at most 4 KB: enough to see the values, bounded however large outputs get."""
    text = json.dumps(value, sort_keys=True, default=str)
    return value if len(text) <= MAX_SHARED_CONTEXT_CHARS else text[:MAX_SHARED_CONTEXT_CHARS] + "... [truncated]"


class RcaAgent:
    def __init__(self, client: anthropic.AsyncAnthropic | None, settings: Settings):
        self._client = client
        self._settings = settings
        self._off_reason = off_reason(client)

    @property
    def enabled(self) -> bool:
        """True only when a request could actually be sent: a client exists and it found credentials."""
        return self._off_reason is None

    @property
    def off_reason(self) -> str | None:
        """Why analysis is off: "disabled" (RCA_LLM_ENABLED=false) or "no credentials"; None when on."""
        return self._off_reason

    async def analyse(self, context: RcaContext) -> RcaOutcome:
        if self._off_reason == "disabled":
            return RcaOutcome("SKIPPED", error="Claude is switched off (RCA_LLM_ENABLED=false)")
        if self._off_reason == "no credentials":
            return RcaOutcome("SKIPPED", error=NO_CREDENTIALS)
        prompt = build_user_prompt(context)
        problems: str | None = None
        for attempt in (1, 2):
            text = prompt if problems is None else prompt + RETRY_NOTE.format(problems=problems)
            try:
                response = await self._request(text)
            except ValidationError as error:
                # Structured output keeps the JSON shape, but constraints such as confidence <= 1
                # are checked here, after the fact. One retry, told what was wrong.
                problems = "\n".join(f"- {'.'.join(map(str, e['loc']))}: {e['msg']}" for e in error.errors())
                log.warning("Report failed validation on attempt %d: %s", attempt, problems)
                continue
            except TypeError as error:
                if "Could not resolve authentication method" in str(error):
                    return RcaOutcome("SKIPPED", error=NO_CREDENTIALS)
                raise
            except anthropic.AuthenticationError:
                return RcaOutcome("FAILED", error="Anthropic rejected the credentials (401); check ANTHROPIC_API_KEY")
            except anthropic.PermissionDeniedError as error:
                return RcaOutcome(
                    "FAILED", error=f"The credentials may not use {self._settings.model}: {error.message}"
                )
            except anthropic.RateLimitError:
                return RcaOutcome("FAILED", error="Rate limited by the Anthropic API, even after the SDK's retries")
            except anthropic.BadRequestError as error:
                return RcaOutcome("FAILED", error=f"The Anthropic API rejected the request: {error.message}")
            except anthropic.APIStatusError as error:
                return RcaOutcome("FAILED", error=f"Anthropic API error {error.status_code}: {error.message}")
            except anthropic.APIConnectionError as error:
                return RcaOutcome("FAILED", error=f"Could not reach the Anthropic API: {error}")
            return self._interpret(response)
        return RcaOutcome("FAILED", error="The report did not satisfy the schema twice:\n" + (problems or ""))

    async def _request(self, prompt: str):
        options: dict[str, Any] = {}
        if self._settings.fallbacks_enabled:
            options = {"betas": [FALLBACK_BETA], "fallbacks": "default"}
        return await self._client.beta.messages.parse(
            model=self._settings.model,
            max_tokens=self._settings.max_tokens,
            output_config={"effort": self._settings.effort},
            # The instructions never change, so they are marked as the cacheable prefix. Caching needs a
            # minimum prefix length (512 tokens on Claude Opus 5.5); today's instructions are shorter,
            # so the marker only starts saving money if they grow.
            system=[{"type": "text", "text": SYSTEM_PROMPT, "cache_control": {"type": "ephemeral"}}],
            messages=[{"role": "user", "content": prompt}],
            output_format=RcaReport,
            **options,
        )

    def _interpret(self, response) -> RcaOutcome:
        usage = getattr(response, "usage", None)
        tokens = {
            "input_tokens": getattr(usage, "input_tokens", None),
            "output_tokens": getattr(usage, "output_tokens", None),
        }
        fallback_used = any(
            getattr(entry, "type", None) == "fallback_message" for entry in (getattr(usage, "iterations", None) or [])
        )
        # Branch on stop_reason before reading content: a refusal has no (or partial) content.
        if response.stop_reason == "refusal":
            details = getattr(response, "stop_details", None)
            category = getattr(details, "category", None) if details else None
            return RcaOutcome(
                "REFUSED",
                model=response.model,
                fallback_used=fallback_used,
                error=f"Declined by a safety classifier (category: {category or 'unspecified'})",
                **tokens,
            )
        if response.stop_reason == "max_tokens":
            return RcaOutcome(
                "FAILED",
                model=response.model,
                fallback_used=fallback_used,
                error="The report was cut off at max_tokens; raise RCA_MAX_TOKENS",
                **tokens,
            )
        report = response.parsed_output
        if report is None:
            return RcaOutcome("FAILED", model=response.model, error="No structured report in the response", **tokens)
        log.info("RCA done by %s%s: %s", response.model, " (fallback)" if fallback_used else "", report.summary)
        return RcaOutcome("DONE", report=report, model=response.model, fallback_used=fallback_used, **tokens)


NO_CREDENTIALS = "No Anthropic credentials: set ANTHROPIC_API_KEY (or ANTHROPIC_AUTH_TOKEN) for this service"


def off_reason(client: anthropic.AsyncAnthropic | None) -> str | None:
    """Whether the client can send anything, judged the way the SDK judges it.

    The SDK resolves credentials when the client is built: an API key, an auth token, or a token
    provider (an Anthropic profile or workload identity, which it keeps behind a token cache). A
    client without any of them refuses every request, even to a proxy set by ANTHROPIC_BASE_URL.
    """
    if client is None:
        return "disabled"
    has_token_provider = getattr(client, "_token_cache", None) is not None
    if client.api_key or client.auth_token or has_token_provider:
        return None
    return "no credentials"


def make_client(settings: Settings) -> anthropic.AsyncAnthropic | None:
    """The SDK resolves credentials itself (ANTHROPIC_API_KEY and friends) and honours
    ANTHROPIC_BASE_URL. Construction does not need credentials; a request without them fails."""
    if not settings.llm_enabled:
        return None
    return anthropic.AsyncAnthropic(timeout=settings.llm_timeout_seconds, max_retries=settings.llm_max_retries)
