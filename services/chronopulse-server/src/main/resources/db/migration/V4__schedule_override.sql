-- V4: schedule overrides that survive re-registration (plan/phase-9-schedule-override.md).
--
--   cron_expression  the cron that RUNS; the cron loop reads only this column (unchanged)
--   declared_cron    the cron the owning service's code sent at its last registration
--   cron_overridden  TRUE once PATCH /schedule set cron_expression; registration then keeps it
--
-- Rolling back to a server jar older than V4 requires dropping wf_def_cron_override_consistent
-- first: old code writes cron_expression without declared_cron, which the constraint rejects.

ALTER TABLE workflow_definitions
    ADD COLUMN declared_cron   VARCHAR(64),
    ADD COLUMN cron_overridden BOOLEAN NOT NULL DEFAULT FALSE;

-- A PATCH made before this migration cannot be told apart from a declared cron; treat it as one.
UPDATE workflow_definitions SET declared_cron = cron_expression;

-- Unless overridden, the running cron is the declared one. IS NOT DISTINCT FROM: NULL equals NULL.
ALTER TABLE workflow_definitions
    ADD CONSTRAINT wf_def_cron_override_consistent
    CHECK (cron_overridden OR cron_expression IS NOT DISTINCT FROM declared_cron);
