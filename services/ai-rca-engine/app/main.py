"""Application wiring. `uv run uvicorn app.main:app --port 8000`"""

import asyncio
import contextlib
import logging
from collections.abc import AsyncIterator
from dataclasses import dataclass

import anthropic
import httpx
from fastapi import FastAPI

from app.api import router
from app.config import Settings
from app.consumer import ConsumerState, consume_forever
from app.control_api import ChronoPulseClient
from app.db import create_engine, create_schema, session_factory
from app.incidents import IncidentService
from app.notifier import Notifier
from app.pipeline import RcaPipeline
from app.rca_agent import RcaAgent, make_client

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
logging.getLogger("aiokafka").setLevel(logging.WARNING)
logging.getLogger("httpx").setLevel(logging.WARNING)

_DEFAULT = object()


@dataclass
class Services:
    settings: Settings
    incidents: IncidentService
    agent: RcaAgent
    pipeline: RcaPipeline
    consumer_state: ConsumerState


def create_app(
    settings: Settings | None = None, *, anthropic_client=_DEFAULT, http_client: httpx.AsyncClient | None = None
) -> FastAPI:
    """Builds the app. Tests pass their own settings, a fake Claude client and an HTTP client."""
    settings = settings or Settings()

    @contextlib.asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        engine = create_engine(settings.database_url)
        await create_schema(engine)
        http = http_client or httpx.AsyncClient(timeout=settings.http_timeout_seconds)
        client: anthropic.AsyncAnthropic | None = (
            make_client(settings) if anthropic_client is _DEFAULT else anthropic_client
        )
        incidents = IncidentService(session_factory(engine), settings)
        agent = RcaAgent(client, settings)
        pipeline = RcaPipeline(
            incidents,
            ChronoPulseClient(http, settings.control_plane_url, settings.telemetry_url),
            agent,
            Notifier(http, settings.webhook_url),
        )
        state = ConsumerState()
        app.state.services = Services(settings, incidents, agent, pipeline, state)

        requeued = await pipeline.requeue_pending()
        if requeued:
            logging.getLogger(__name__).info("Re-queued %d unfinished analyses", requeued)
        tasks = [asyncio.create_task(pipeline.run_worker(), name="rca-worker")]
        if settings.consume_alerts:
            tasks.append(asyncio.create_task(consume_forever(settings, pipeline, state), name="alert-consumer"))
        try:
            yield
        finally:
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            if http_client is None:
                await http.aclose()
            if client is not None and anthropic_client is _DEFAULT:
                await client.close()
            await engine.dispose()

    app = FastAPI(title="ChronoPulse AI RCA engine", lifespan=lifespan)
    app.include_router(router)
    return app


app = create_app()
