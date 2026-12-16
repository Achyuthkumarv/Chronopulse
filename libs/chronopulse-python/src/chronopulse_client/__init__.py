"""Run ChronoPulse workflow steps in a FastAPI service.

from chronopulse_client import ChronoPulse, TaskContext

chrono = ChronoPulse(server_url=..., callback_base_url=..., hmac_secret=..., owner_service=...)

@chrono.task(workflow="nightly-report", step="gather", cron="0 0 2 * * *")
def gather(ctx: TaskContext) -> dict: ...

app = FastAPI(lifespan=chrono.lifespan)
app.include_router(chrono.router())
"""

from chronopulse_client.client import ChronoPulse, TaskSpec
from chronopulse_client.context import MissingUpstreamError, TaskContext

__all__ = ["ChronoPulse", "MissingUpstreamError", "TaskContext", "TaskSpec"]
