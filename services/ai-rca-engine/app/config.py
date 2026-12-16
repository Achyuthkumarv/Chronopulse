"""Settings, read from environment variables prefixed with RCA_ (for example RCA_MODEL).

Anthropic credentials are not part of these settings: the SDK reads ANTHROPIC_API_KEY (or
ANTHROPIC_AUTH_TOKEN, or a profile from Anthropic's CLI) itself, so the key never passes through
this code.
"""

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_prefix="RCA_", env_file=".env", extra="ignore")

    # Kafka: where the telemetry stream processor publishes its alerts.
    kafka_bootstrap_servers: str = "localhost:9092"
    alerts_topic: str = "job.anomaly.alerts"
    consumer_group: str = "ai-rca-engine"
    consume_alerts: bool = True

    # The other ChronoPulse services, read for context.
    control_plane_url: str = "http://localhost:8080"
    telemetry_url: str = "http://localhost:8082"
    http_timeout_seconds: float = 5.0

    # Incident store. SQLite for development; a postgresql+asyncpg:// URL works the same way.
    database_url: str = "sqlite+aiosqlite:///./rca.db"

    # Clustering.
    similarity_threshold: float = 0.85
    open_incident_window_hours: int = 24
    rerun_rca_at_occurrences: int = 10

    # Root-cause analysis with Claude.
    llm_enabled: bool = True
    model: str = "claude-opus-5-5"
    effort: str = "high"
    max_tokens: int = 16000
    fallbacks_enabled: bool = True
    llm_timeout_seconds: float = 300.0
    llm_max_retries: int = 2

    # Optional Slack-compatible incoming webhook for finished reports.
    webhook_url: str | None = None
