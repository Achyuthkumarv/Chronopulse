-- The stream processor's own schema, in its own database.

-- Every event id seen, so redelivered events (at-least-once) are applied only once.
-- Kept a little longer than the topic's 7-day retention, after which no redelivery is possible.
CREATE TABLE processed_events (
    event_id     UUID PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_processed_events_age ON processed_events (processed_at);

-- One row per step per minute: how many attempts ended, and how.
CREATE TABLE step_metrics_minute (
    workflow_name   VARCHAR(128) NOT NULL,
    step_key        VARCHAR(64)  NOT NULL,
    minute          TIMESTAMPTZ  NOT NULL,
    attempts        INT          NOT NULL DEFAULT 0,
    failures        INT          NOT NULL DEFAULT 0,
    dead_letters    INT          NOT NULL DEFAULT 0,
    duration_sum_ms BIGINT       NOT NULL DEFAULT 0,
    duration_max_ms BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (workflow_name, step_key, minute)
);

CREATE TABLE anomaly_alerts (
    alert_id      UUID PRIMARY KEY,
    alert_type    VARCHAR(32)      NOT NULL,
    workflow_name VARCHAR(128)     NOT NULL,
    step_key      VARCHAR(64),
    attempts      INT              NOT NULL,
    failures      INT              NOT NULL,
    failure_rate  DOUBLE PRECISION NOT NULL,
    payload       JSONB            NOT NULL,
    created_at    TIMESTAMPTZ      NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_alerts_recent ON anomaly_alerts (created_at DESC);
