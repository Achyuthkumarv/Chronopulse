-- V2: terminal run states (phase 5, spec gap G1).
--
-- Runs now finish: COMPLETED when every task completed, FAILED when any task was dead-lettered.
-- Tasks downstream of a dead-lettered task become SKIPPED; status is VARCHAR, so the new value
-- needs no DDL.

ALTER TABLE workflow_runs ADD COLUMN failure_reason TEXT;

-- Deliberately no extra index on task_executions (workflow_run_id, status): the existing
-- UNIQUE (workflow_run_id, step_key) index already narrows every per-run query to a handful of
-- rows, and each additional index would be rewritten on every status change.
