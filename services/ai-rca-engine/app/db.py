"""Incident storage with SQLAlchemy 2.0's async ORM."""

from datetime import UTC, datetime
from uuid import uuid4

from sqlalchemy import JSON, DateTime, Integer, String, Text
from sqlalchemy.ext.asyncio import AsyncEngine, async_sessionmaker, create_async_engine
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


def utcnow() -> datetime:
    return datetime.now(UTC)


class Base(DeclarativeBase):
    pass


class Incident(Base):
    """A group of failures that share a root cause.

    JSON columns are always replaced with new values, never mutated in place: SQLAlchemy does not
    notice an in-place change to a plain JSON list or dict and would silently not save it.
    """

    __tablename__ = "incidents"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid4()))
    fingerprint: Mapped[str] = mapped_column(String(64), index=True)
    status: Mapped[str] = mapped_column(String(16), default="OPEN", index=True)  # OPEN | RESOLVED
    exception_type: Mapped[str | None] = mapped_column(String(256))
    workflow_name: Mapped[str] = mapped_column(String(128), index=True)
    step_key: Mapped[str | None] = mapped_column(String(64))
    affected_steps: Mapped[list] = mapped_column(JSON, default=list)
    first_seen: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    last_seen: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    occurrences: Mapped[int] = mapped_column(Integer, default=1)
    alert_types: Mapped[dict] = mapped_column(JSON, default=dict)
    run_ids: Mapped[list] = mapped_column(JSON, default=list)  # most recent last, at most 20
    sample_error: Mapped[str | None] = mapped_column(Text)
    sample_trace: Mapped[str] = mapped_column(Text)  # normalised
    latest_alert: Mapped[dict] = mapped_column(JSON)  # raw alert of the latest occurrence
    rca_status: Mapped[str] = mapped_column(String(16), default="PENDING")  # PENDING|DONE|FAILED|REFUSED|SKIPPED
    rca_runs: Mapped[int] = mapped_column(Integer, default=0)
    rca_model: Mapped[str | None] = mapped_column(String(64))
    rca_error: Mapped[str | None] = mapped_column(Text)
    rca_generated_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    report: Mapped[dict | None] = mapped_column(JSON)


class ProcessedAlert(Base):
    """Alert ids already applied. Kafka delivers at least once; this makes a redelivery a no-op."""

    __tablename__ = "processed_alerts"

    alert_id: Mapped[str] = mapped_column(String(36), primary_key=True)
    processed_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), default=utcnow)


def create_engine(url: str) -> AsyncEngine:
    return create_async_engine(url)


def session_factory(engine: AsyncEngine) -> async_sessionmaker:
    return async_sessionmaker(engine, expire_on_commit=False)


async def create_schema(engine: AsyncEngine) -> None:
    """Creates missing tables. Enough for one SQLite file; a shared database would use migrations."""
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
