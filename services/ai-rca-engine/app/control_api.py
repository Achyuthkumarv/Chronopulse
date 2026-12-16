"""Reads context from the other ChronoPulse services. Every call is best effort: a missing piece
of context makes the analysis less certain, it never stops it."""

import logging
from typing import Any

import httpx

log = logging.getLogger(__name__)


class ChronoPulseClient:
    def __init__(self, http: httpx.AsyncClient, control_plane_url: str, telemetry_url: str):
        self._http = http
        self._control_plane = control_plane_url.rstrip("/")
        self._telemetry = telemetry_url.rstrip("/")

    async def run(self, run_id: str) -> dict[str, Any] | None:
        return await self._get(f"{self._control_plane}/api/v1/runs/{run_id}")

    async def workflow(self, name: str) -> dict[str, Any] | None:
        return await self._get(f"{self._control_plane}/api/v1/workflows/{name}")

    async def step_metrics(self, workflow: str, step: str, minutes: int = 60) -> dict[str, Any] | None:
        return await self._get(f"{self._telemetry}/api/v1/metrics/{workflow}/{step}", minutes=minutes)

    async def _get(self, url: str, **params: Any) -> dict[str, Any] | None:
        try:
            response = await self._http.get(url, params=params or None)
        except httpx.HTTPError as error:
            log.warning("Could not reach %s: %s", url, error)
            return None
        if response.status_code != 200:
            log.info("%s answered %d; continuing without it", url, response.status_code)
            return None
        return response.json()
