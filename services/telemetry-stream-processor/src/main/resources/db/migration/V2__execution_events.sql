-- Phase 11c: every event is kept for a while, as the execution log of each run.
--
-- The primary key doubles as the duplicate check that processed_events used to do: inserting a
-- redelivered event changes 0 rows. One table with one key and one lifetime replaces two.
-- Stack traces are left out: the server keeps the last one on the task row.
CREATE TABLE execution_events (
    event_id        UUID PRIMARY KEY,
    occurred_at     TIMESTAMPTZ  NOT NULL,
    workflow_run_id UUID         NOT NULL,
    workflow_name   VARCHAR(128) NOT NULL,
    step_key        VARCHAR(64),
    task_id         UUID,
    event_type      VARCHAR(32)  NOT NULL,
    attempt         INT,
    status          VARCHAR(32),
    duration_ms     BIGINT,
    error_message   TEXT
);
CREATE INDEX idx_events_run  ON execution_events (workflow_run_id, occurred_at);
CREATE INDEX idx_events_time ON execution_events (occurred_at);

-- Event ids recorded here before the upgrade are forgotten. Only an event that was being processed
-- at the moment of the upgrade could come again, and it would be counted twice at most once.
DROP TABLE processed_events;

-- Retention deletes old alerts by age.
CREATE INDEX idx_metrics_minute ON step_metrics_minute (minute);
