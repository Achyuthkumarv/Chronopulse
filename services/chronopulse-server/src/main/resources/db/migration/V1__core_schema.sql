-- V1: core scheduling schema, as specified in section 3.2 of the design document.
-- Never edit this file after it has been applied anywhere; add V2__..., V3__... instead.

-- 1. Workflow blueprints, registered dynamically via the API or the starter SDK.
CREATE TABLE workflow_definitions (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workflow_name     VARCHAR(128) NOT NULL,
    version           INT NOT NULL DEFAULT 1,
    owner_service     VARCHAR(128) NOT NULL,
    callback_base_url VARCHAR(256),              -- e.g. http://billing-service:8081
    cron_expression   VARCHAR(64),               -- NULL for on-demand / API-triggered workflows
    timezone          VARCHAR(64) NOT NULL DEFAULT 'UTC',
    steps_definition  JSONB NOT NULL,            -- ordered array of StepSpec objects
    max_retries       INT NOT NULL DEFAULT 3,
    is_active         BOOLEAN NOT NULL DEFAULT TRUE,
    next_run_at       TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (workflow_name, version)
);

-- Partial index: only schedulable definitions are indexed, so the materializer's
-- "what is due?" query stays cheap no matter how many inactive definitions exist.
CREATE INDEX idx_wf_def_due ON workflow_definitions (next_run_at)
    WHERE is_active = TRUE AND next_run_at IS NOT NULL;

-- 2. Workflow run instances: parent record tracking DAG state and shared data.
CREATE TABLE workflow_runs (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    definition_id   UUID NOT NULL REFERENCES workflow_definitions(id),
    workflow_name   VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) UNIQUE,
    status          VARCHAR(32) NOT NULL,        -- RUNNING, COMPLETED, FAILED
    shared_context  JSONB NOT NULL DEFAULT '{}'::jsonb,
    started_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at     TIMESTAMPTZ
);

-- Not in the spec: backs "list the runs of a workflow, newest first".
CREATE INDEX idx_runs_by_definition ON workflow_runs (definition_id, started_at DESC);

-- 3. Atomic task executions, polled by workers with FOR UPDATE SKIP LOCKED.
CREATE TABLE task_executions (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workflow_run_id  UUID NOT NULL REFERENCES workflow_runs(id) ON DELETE CASCADE,
    step_key         VARCHAR(64) NOT NULL,
    execution_mode   VARCHAR(32) NOT NULL,       -- HTTP_CALLBACK, KAFKA_COMMAND
    target_endpoint  VARCHAR(256) NOT NULL,
    depends_on       TEXT[] NOT NULL DEFAULT '{}',
    input_payload    JSONB NOT NULL DEFAULT '{}'::jsonb,
    output_payload   JSONB,
    status           VARCHAR(32) NOT NULL,       -- BLOCKED, PENDING, LEASED, COMPLETED, DEAD_LETTER
    attempt_count    INT NOT NULL DEFAULT 0,
    max_retries      INT NOT NULL DEFAULT 3,
    timeout_ms       INT NOT NULL DEFAULT 30000,
    scheduled_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    worker_id        VARCHAR(128),
    lease_expires_at TIMESTAMPTZ,
    fencing_token    BIGINT NOT NULL DEFAULT 0,
    last_error       TEXT,
    last_stack_trace TEXT,
    started_at       TIMESTAMPTZ,
    finished_at      TIMESTAMPTZ,
    UNIQUE (workflow_run_id, step_key)
);

-- The worker poll index holds only PENDING rows. Completed history never enters it,
-- so it stays a few pages in size even with millions of finished tasks.
CREATE INDEX idx_task_poll ON task_executions (scheduled_at ASC)
    WHERE status = 'PENDING';

-- The lease reaper's index holds only rows currently leased.
CREATE INDEX idx_task_expired_leases ON task_executions (lease_expires_at)
    WHERE status = 'LEASED';
