-- V5: what a cron tick does while an earlier run of the same workflow is still going (plan/phase-11, 11d).
--
--   ALLOW  start another run anyway (the behaviour before V5, so existing rows get it)
--   SKIP   do nothing for this tick; the server logs it and emits a RUN_SKIPPED event
--
-- Manual triggers ignore it: they are an explicit request.
ALTER TABLE workflow_definitions
    ADD COLUMN overlap_policy VARCHAR(8) NOT NULL DEFAULT 'ALLOW'
        CONSTRAINT wf_def_overlap_policy CHECK (overlap_policy IN ('ALLOW', 'SKIP'));

-- Cancelled runs and tasks need no DDL: status is a VARCHAR. CANCELLED joins RUNNING, COMPLETED and
-- FAILED (runs) and the task statuses listed in V1.
