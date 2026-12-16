"""The ChronoPulse client: declare steps with a decorator, register them, run them when dispatched.

It mirrors the Spring Boot starter piece by piece:

    Java starter                                  Python client
    @ChronoTask                                   @chrono.task(...)
    ChronoTaskRegistry (+ its startup checks)     ChronoPulse._tasks, ChronoPulse.problems()
    WorkflowRegistrar                             ChronoPulse.lifespan / register_all()
    ChronoExecutionEndpoint + HmacRequestVerifier ChronoPulse.router() / handle_dispatch()
    TaskInvoker                                   ChronoPulse._invoke()
    TaskContext                                   chronopulse_client.TaskContext

Only HTTP mode (HTTP_CALLBACK). The server POSTs each step to ``callback_base_url + execute_path``
and waits for the answer, so a step must finish within its ``timeout_ms``.
"""

import asyncio
import inspect
import json
import logging
import re
import time
import traceback
from collections.abc import AsyncIterator, Callable
from contextlib import asynccontextmanager
from dataclasses import dataclass
from typing import Any

import httpx
from fastapi import APIRouter, FastAPI, Request, Response
from fastapi.encoders import jsonable_encoder
from fastapi.responses import JSONResponse

from chronopulse_client import signing
from chronopulse_client.context import TaskContext

log = logging.getLogger("chronopulse_client")

WORKFLOW_NAME = re.compile(r"[a-z0-9][a-z0-9-]*")
OVERLAP_POLICIES = ("ALLOW", "SKIP")
# The server refuses more (WorkflowValidator.MAX_RETRIES_LIMIT); failing here says so at import time.
MAX_RETRIES_LIMIT = 20


@dataclass(frozen=True)
class TaskSpec:
    """One declared step: what ``@chrono.task(...)`` was given, plus the function."""

    workflow: str
    step: str
    depends_on: tuple[str, ...]
    cron: str | None
    timezone: str | None
    overlap: str
    max_retries: int
    timeout_ms: int
    fn: Callable[..., Any]
    takes_context: bool

    def describe(self) -> str:
        return f"{self.fn.__module__}.{self.fn.__qualname__}"


class ChronoPulse:
    """A service's connection to the ChronoPulse server.

    Args:
        server_url: where the scheduler runs, e.g. ``http://localhost:8080``.
        callback_base_url: how the server reaches *this* service, e.g. ``http://localhost:8083``.
        hmac_secret: the secret the server signs dispatches with (``CHRONOPULSE_HMAC_SECRET``).
        owner_service: this service's name, shown in the UI.
        execute_path: the path the server POSTs steps to.
        max_clock_skew_seconds: how old (or how far in the future) a signed dispatch may be.
        registration_retry_seconds: pause between registration attempts while the server is down.
        http_transport: for tests, an ``httpx`` transport that replaces the network.
        clock: for tests, returns the current Unix time in seconds.
    """

    def __init__(
        self,
        server_url: str,
        callback_base_url: str,
        hmac_secret: str,
        owner_service: str,
        *,
        execute_path: str = "/chronopulse/execute",
        max_clock_skew_seconds: float = 300,
        registration_retry_seconds: float = 5,
        http_transport: httpx.AsyncBaseTransport | None = None,
        clock: Callable[[], float] = time.time,
    ) -> None:
        if not hmac_secret:
            raise ValueError("hmac_secret is required: it must equal the server's CHRONOPULSE_HMAC_SECRET")
        self.server_url = server_url.rstrip("/")
        self.callback_base_url = callback_base_url.rstrip("/")
        self.owner_service = owner_service
        self.execute_path = execute_path
        self._secret = hmac_secret
        self._max_skew = max_clock_skew_seconds
        self._retry_seconds = registration_retry_seconds
        self._transport = http_transport
        self._clock = clock
        self._tasks: dict[str, dict[str, TaskSpec]] = {}

    # ---------------------------------------------------------------- declaring steps

    def task(
        self,
        *,
        workflow: str,
        step: str,
        depends_on: list[str] | tuple[str, ...] = (),
        cron: str | None = None,
        timezone: str | None = None,
        overlap: str = "ALLOW",
        max_retries: int = 3,
        timeout_ms: int = 30_000,
    ) -> Callable[[Callable[..., Any]], Callable[..., Any]]:
        """Marks a function as one step of a workflow (Java: ``@ChronoTask``).

        All functions naming the same ``workflow`` form its DAG. The function takes no argument or
        one :class:`TaskContext`; it may be ``async``. It returns a dict, anything FastAPI can turn
        into JSON (a pydantic model, a dataclass), or nothing. Raising fails the attempt and the
        server retries it with backoff.

        ``cron`` (Spring's 6 fields, seconds first), ``timezone`` and ``overlap`` belong to the whole
        workflow: declare them on one step. ``overlap="SKIP"`` on any step makes cron ticks skip while
        an earlier run is still going.
        """

        def register(fn: Callable[..., Any]) -> Callable[..., Any]:
            if not WORKFLOW_NAME.fullmatch(workflow):
                raise ValueError(f"workflow '{workflow}' must be lower-case kebab-case, e.g. nightly-report")
            if not step:
                raise ValueError(f"{fn.__qualname__}: step must not be empty")
            if overlap not in OVERLAP_POLICIES:
                raise ValueError(f"overlap must be one of {OVERLAP_POLICIES}, got {overlap!r}")
            if not 0 <= max_retries <= MAX_RETRIES_LIMIT:
                raise ValueError(f"max_retries must be between 0 and {MAX_RETRIES_LIMIT}, got {max_retries}")
            if timeout_ms <= 0:
                raise ValueError(f"timeout_ms must be positive, got {timeout_ms}")
            params = len(inspect.signature(fn).parameters)
            if params > 1:
                raise TypeError(f"{fn.__qualname__} must take no argument or one TaskContext, not {params}")
            spec = TaskSpec(
                workflow=workflow,
                step=step,
                depends_on=tuple(depends_on),
                cron=cron.strip() if cron and cron.strip() else None,
                timezone=timezone.strip() if timezone and timezone.strip() else None,
                overlap=overlap,
                max_retries=max_retries,
                timeout_ms=timeout_ms,
                fn=fn,
                takes_context=params == 1,
            )
            steps = self._tasks.setdefault(workflow, {})
            if step in steps:
                first, second = steps[step].describe(), spec.describe()
                raise ValueError(f"workflow '{workflow}' step '{step}' is declared twice: {first} and {second}")
            steps[step] = spec
            return fn

        return register

    def problems(self) -> list[str]:
        """Declaration mistakes that can only be seen once every step is declared."""
        found: list[str] = []
        for workflow, steps in self._tasks.items():
            crons = sorted({s.cron for s in steps.values() if s.cron})
            zones = sorted({s.timezone for s in steps.values() if s.timezone})
            for s in steps.values():
                found += [
                    f"workflow '{workflow}': step '{s.step}' ({s.describe()}) depends on unknown step '{d}'"
                    for d in s.depends_on
                    if d not in steps
                ]
            if len(crons) > 1:
                found.append(f"workflow '{workflow}': steps declare different crons {crons}; declare it once")
            if len(zones) > 1:
                found.append(f"workflow '{workflow}': steps declare different timezones {zones}")
        return found

    # ---------------------------------------------------------------- registering

    def registration_requests(self) -> list[dict[str, Any]]:
        """What is sent to ``POST /api/v1/workflows/register``: one body per workflow, steps sorted by key.

        Sorting keeps the content identical across restarts, so the server sees "unchanged" and
        does not create a new version each time the service starts.
        """
        requests = []
        for workflow, steps in self._tasks.items():
            ordered = sorted(steps.values(), key=lambda s: s.step)
            requests.append(
                {
                    "workflowName": workflow,
                    "ownerService": self.owner_service,
                    "callbackBaseUrl": self.callback_base_url,
                    "cronExpression": next((s.cron for s in ordered if s.cron), None),
                    "timezone": next((s.timezone for s in ordered if s.timezone), None),
                    "maxRetries": None,
                    "overlap": "SKIP" if any(s.overlap == "SKIP" for s in ordered) else "ALLOW",
                    "steps": [
                        {
                            "stepKey": s.step,
                            "dependsOn": list(s.depends_on),
                            "executionMode": "HTTP_CALLBACK",
                            "targetEndpoint": self.execute_path,
                            "maxRetries": s.max_retries,
                            "timeoutMs": s.timeout_ms,
                        }
                        for s in ordered
                    ],
                }
            )
        return requests

    async def register_all(self) -> list[dict[str, Any]]:
        """Registers every workflow, retrying while the server is unreachable or answers 5xx.

        A 4xx means the server rejected the definition; sending it again cannot help, so that
        workflow is logged and skipped. Returns the server's answers for the accepted ones.
        """
        answers = []
        async with httpx.AsyncClient(base_url=self.server_url, transport=self._transport, timeout=10) as http:
            for body in self.registration_requests():
                answer = await self._register_one(http, body)
                if answer is not None:
                    answers.append(answer)
        return answers

    async def _register_one(self, http: httpx.AsyncClient, body: dict[str, Any]) -> dict[str, Any] | None:
        name = body["workflowName"]
        while True:
            try:
                response = await http.post("/api/v1/workflows/register", json=body)
            except httpx.HTTPError as e:
                log.warning(
                    "ChronoPulse server at %s not reachable (%s); retrying in %ss",
                    self.server_url,
                    e,
                    self._retry_seconds,
                )
                await asyncio.sleep(self._retry_seconds)
                continue
            if response.status_code < 300:
                answer = response.json()
                log.info(
                    "Registered workflow %s v%s with ChronoPulse (%s)",
                    name,
                    answer.get("version"),
                    "new version" if answer.get("created") else "unchanged",
                )
                if answer.get("cronOverridden") and answer.get("cronExpression") != body["cronExpression"]:
                    log.warning(
                        "Workflow %s: the ChronoPulse server keeps cron %r, set through its API; the code declares %r. "
                        "DELETE /api/v1/workflows/%s/schedule/override on the server to use the cron from the code.",
                        name,
                        answer.get("cronExpression"),
                        body["cronExpression"],
                        name,
                    )
                return answer
            if response.status_code < 500:
                log.error("ChronoPulse rejected workflow %s: %s", name, response.text)
                return None
            log.warning("ChronoPulse server answered %s; retrying in %ss", response.status_code, self._retry_seconds)
            await asyncio.sleep(self._retry_seconds)

    @asynccontextmanager
    async def lifespan(self, app: FastAPI | None = None) -> AsyncIterator[None]:
        """Use as ``FastAPI(lifespan=chrono.lifespan)``.

        At startup: checks the declarations (a mistake stops the service, as in the Java starter),
        then registers in the background, so the service starts even while the server is down.
        At shutdown: stops a registration that is still retrying.
        """
        problems = self.problems()
        if problems:
            raise RuntimeError("Invalid ChronoPulse task declarations:\n - " + "\n - ".join(problems))
        registering = asyncio.create_task(self.register_all(), name="chronopulse-registrar") if self._tasks else None
        if registering is None:
            log.info("No @chrono.task functions declared; nothing to register with ChronoPulse")
        try:
            yield
        finally:
            if registering is not None and not registering.done():
                registering.cancel()
                try:
                    await registering
                except asyncio.CancelledError:
                    pass

    # ---------------------------------------------------------------- running steps

    def router(self) -> APIRouter:
        """The endpoint the server dispatches steps to. Add it with ``app.include_router(chrono.router())``."""
        router = APIRouter()

        @router.post(self.execute_path, include_in_schema=False)
        async def execute(request: Request) -> Response:
            status, body = await self.handle_dispatch(
                request.headers.get(signing.TIMESTAMP_HEADER),
                await request.body(),  # raw bytes: the signature covers exactly these
                request.headers.get(signing.SIGNATURE_HEADER),
            )
            return Response(status_code=status) if body is None else JSONResponse(body, status_code=status)

        return router

    async def handle_dispatch(
        self, timestamp: str | None, body: bytes, signature: str | None
    ) -> tuple[int, dict[str, Any] | None]:
        """The protocol, without HTTP: 401 for a missing or wrong signature, 404 for an unknown step,
        otherwise 200 whose ``success`` says whether the step itself succeeded."""
        if not signing.verify(self._secret, timestamp, body, signature, self._max_skew, self._clock()):
            log.warning("Rejected a dispatch with a missing or invalid signature")
            return 401, None
        try:
            ctx = TaskContext.from_dispatch(json.loads(body))
        except (ValueError, KeyError, TypeError) as e:
            return 400, _failed(f"Malformed dispatch: {e}", None)
        spec = self._tasks.get(ctx.workflow_name, {}).get(ctx.step_key)
        if spec is None:
            return 404, _failed(f"No @chrono.task for workflow '{ctx.workflow_name}' step '{ctx.step_key}'", None)
        result = await self._invoke(spec, ctx)
        log.info(
            "%s/%s %s (run %s, token %s)",
            ctx.workflow_name,
            ctx.step_key,
            "ok" if result["success"] else f"failed: {result['errorMessage']}",
            ctx.workflow_run_id,
            ctx.fencing_token,
        )
        return 200, result

    async def _invoke(self, spec: TaskSpec, ctx: TaskContext) -> dict[str, Any]:
        """Runs the function and turns whatever happened into a TaskDispatchResponse body."""
        args = (ctx,) if spec.takes_context else ()
        try:
            if inspect.iscoroutinefunction(spec.fn):
                value = await spec.fn(*args)
            else:
                # A plain function may block (requests, time.sleep, a database driver): run it in a
                # worker thread so the service keeps answering other dispatches meanwhile.
                value = await asyncio.to_thread(spec.fn, *args)
            return {"success": True, "output": _to_output(value), "errorMessage": None, "stackTrace": None}
        except Exception as e:  # any failure of user code is a failed attempt, not a crash
            message = f"{type(e).__name__}: {e}" if str(e) else type(e).__name__
            return _failed(message, traceback.format_exc())


def _to_output(value: Any) -> dict[str, Any]:
    """None becomes {}, a dict stays, anything else JSON-able is converted; a non-object goes under "value"."""
    if value is None:
        return {}
    converted = jsonable_encoder(value)
    return converted if isinstance(converted, dict) else {"value": converted}


def _failed(message: str, stack_trace: str | None) -> dict[str, Any]:
    return {"success": False, "output": {}, "errorMessage": message, "stackTrace": stack_trace}
