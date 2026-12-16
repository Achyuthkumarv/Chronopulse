"""Wire formats: the alerts this service consumes, the report Claude produces, the API it serves."""

from datetime import datetime
from enum import StrEnum
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel


class _CamelModel(BaseModel):
    """Matches the Java records' camelCase JSON while keeping snake_case attributes in Python."""

    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="ignore")


class TelemetryEvent(_CamelModel):
    """Mirror of com.chronopulse.api.TelemetryEvent."""

    event_id: UUID
    event_type: str
    workflow_name: str | None = None
    workflow_run_id: UUID | None = None
    task_id: UUID | None = None
    step_key: str | None = None
    attempt: int | None = None
    duration_ms: int | None = None
    error_message: str | None = None
    stack_trace: str | None = None
    worker_id: str | None = None
    status: str | None = None
    timestamp: datetime


class AnomalyAlert(_CamelModel):
    """Mirror of com.chronopulse.api.AnomalyAlert."""

    alert_id: UUID
    type: str
    workflow_name: str
    step_key: str | None = None
    window_seconds: int
    attempts: int
    failures: int
    failure_rate: float
    sample_event: TelemetryEvent
    timestamp: datetime


# --- The root-cause report. Its JSON schema is what Claude's structured output is held to. ---


class Category(StrEnum):
    DEPENDENCY_DOWN = "DEPENDENCY_DOWN"
    BAD_INPUT = "BAD_INPUT"
    TIMEOUT = "TIMEOUT"
    BUG = "BUG"
    CONFIG = "CONFIG"
    UNKNOWN = "UNKNOWN"


class Evidence(BaseModel):
    statement: str = Field(description="One observation from the data that supports the probable cause.")
    source: str = Field(
        description="Where it comes from, e.g. stack_trace, error_message, run.tasks.<step>, "
        "shared_context.<step>, metrics, workflow.steps"
    )


class RcaReport(BaseModel):
    summary: str = Field(description="What is failing and its impact, in one or two plain sentences.")
    probable_cause: str = Field(description="The most likely root cause, as specific as the data allows.")
    category: Category
    confidence: float = Field(ge=0, le=1, description="0 to 1: how strongly the data supports probable_cause.")
    evidence: list[Evidence]
    remediation: list[str] = Field(description="Concrete steps for the engineer, most urgent first.")


# --- API views ---


class IncidentView(BaseModel):
    id: str
    status: str
    fingerprint: str
    exception_type: str | None
    workflow_name: str
    step_key: str | None
    affected_steps: list[str]
    first_seen: datetime
    last_seen: datetime
    occurrences: int
    alert_types: dict[str, int]
    run_ids: list[str]
    sample_error: str | None
    sample_trace: str
    rca_status: str
    rca_runs: int
    rca_model: str | None
    rca_error: str | None
    rca_generated_at: datetime | None
    report: RcaReport | None
