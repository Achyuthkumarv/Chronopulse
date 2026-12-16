package com.chronopulse.server.repository;

import static com.chronopulse.server.repository.JdbcRows.instant;
import static com.chronopulse.server.repository.JdbcRows.timestamp;
import static com.chronopulse.server.repository.JdbcRows.uuid;

import com.chronopulse.server.domain.NewRun;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.WorkflowRun;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code workflow_runs}. */
@Repository
public class WorkflowRunRepository {

    private static final RowMapper<WorkflowRun> ROW_MAPPER = (rs, rowNum) -> new WorkflowRun(
            uuid(rs, "id"),
            uuid(rs, "definition_id"),
            rs.getString("workflow_name"),
            rs.getString("idempotency_key"),
            RunStatus.valueOf(rs.getString("status")),
            rs.getString("failure_reason"),
            rs.getString("shared_context"),
            instant(rs, "started_at"),
            instant(rs, "finished_at"));

    private final JdbcClient jdbc;

    public WorkflowRunRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts a RUNNING run with an empty shared context and returns its id. */
    public UUID insert(NewRun run) {
        return jdbc.sql("""
                        INSERT INTO workflow_runs (definition_id, workflow_name, idempotency_key, status, started_at)
                        VALUES (:definitionId, :workflowName, :idempotencyKey, 'RUNNING', COALESCE(CAST(:startsAt AS timestamptz), NOW()))
                        RETURNING id
                        """)
                .param("definitionId", run.definitionId())
                .param("workflowName", run.workflowName())
                .param("idempotencyKey", run.idempotencyKey())
                .param("startsAt", timestamp(run.startsAt()))
                .query(UUID.class)
                .single();
    }

    /**
     * Inserts a run unless one with the same idempotency key already exists.
     *
     * <p>{@code ON CONFLICT DO NOTHING} lets the unique constraint arbitrate without raising an error,
     * so the surrounding transaction stays usable and can read the existing run. If another
     * transaction is inserting the same key right now, Postgres makes this one wait for it to finish
     * first. A {@code null} key never conflicts because NULLs are distinct in a unique constraint.
     *
     * @return the new run's id, or empty when the key was already used
     */
    public Optional<UUID> insertIfAbsent(NewRun run) {
        return jdbc.sql("""
                        INSERT INTO workflow_runs (definition_id, workflow_name, idempotency_key, status, started_at)
                        VALUES (:definitionId, :workflowName, :idempotencyKey, 'RUNNING', COALESCE(CAST(:startsAt AS timestamptz), NOW()))
                        ON CONFLICT (idempotency_key) DO NOTHING
                        RETURNING id
                        """)
                .param("definitionId", run.definitionId())
                .param("workflowName", run.workflowName())
                .param("idempotencyKey", run.idempotencyKey())
                .param("startsAt", timestamp(run.startsAt()))
                .query(UUID.class)
                .optional();
    }

    public Optional<WorkflowRun> findByIdempotencyKey(String key) {
        return jdbc.sql("SELECT * FROM workflow_runs WHERE idempotency_key = :key")
                .param("key", key)
                .query(ROW_MAPPER)
                .optional();
    }

    /** Most recent runs of every version of a workflow, newest first. */
    public List<WorkflowRun> findRecentByWorkflowName(String workflowName, int limit) {
        return jdbc.sql("""
                        SELECT r.* FROM workflow_runs r
                        WHERE r.definition_id IN (SELECT id FROM workflow_definitions WHERE workflow_name = :name)
                        ORDER BY r.started_at DESC
                        LIMIT :limit
                        """)
                .param("name", workflowName)
                .param("limit", limit)
                .query(ROW_MAPPER)
                .list();
    }

    /** The run, row-locked until the transaction ends, so its status cannot change underneath the caller. */
    public Optional<WorkflowRun> findByIdForUpdate(UUID id) {
        return jdbc.sql("SELECT * FROM workflow_runs WHERE id = :id FOR UPDATE")
                .param("id", id)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * Marks a RUNNING run CANCELLED.
     *
     * @return 1 if it was cancelled, 0 if it had already finished
     */
    public int cancel(UUID runId) {
        return jdbc.sql("""
                        UPDATE workflow_runs
                        SET status = 'CANCELLED', finished_at = NOW(), failure_reason = 'Cancelled'
                        WHERE id = :id AND status = 'RUNNING'
                        """)
                .param("id", runId)
                .update();
    }

    /**
     * The oldest run of any version of a workflow that has started and is still RUNNING; what an
     * overlap policy of SKIP looks for. A delayed run that has not started yet does not count, so a
     * run booked for Friday does not hold up the cron until then. Uses {@code idx_runs_by_definition}.
     */
    public Optional<UUID> findStartedRunning(String workflowName) {
        return jdbc.sql("""
                        SELECT r.id FROM workflow_runs r
                        WHERE r.definition_id IN (SELECT id FROM workflow_definitions WHERE workflow_name = :name)
                          AND r.status = 'RUNNING'
                          AND r.started_at <= NOW()
                        ORDER BY r.started_at
                        LIMIT 1
                        """)
                .param("name", workflowName)
                .query(UUID.class)
                .optional();
    }

    /** Takes the run row's lock until the transaction ends. See {@code RunLifecycleService}. */
    public void lockForUpdate(UUID runId) {
        jdbc.sql("SELECT id FROM workflow_runs WHERE id = :id FOR UPDATE").param("id", runId).query(UUID.class).optional();
    }

    /** A run that {@link #finalizeIfDone} just finished. */
    public record FinishedRun(RunStatus status, String workflowName, String failureReason) {
    }

    /**
     * Moves a RUNNING run to its terminal status once none of its tasks can make progress any more:
     * COMPLETED if every task completed, otherwise FAILED with the dead-lettered steps as the reason.
     *
     * @return the run if this call finished it, empty otherwise
     */
    public Optional<FinishedRun> finalizeIfDone(UUID runId) {
        return jdbc.sql("""
                        UPDATE workflow_runs r
                        SET status = CASE
                                WHEN EXISTS (SELECT 1 FROM task_executions t
                                             WHERE t.workflow_run_id = r.id AND t.status <> 'COMPLETED')
                                THEN 'FAILED' ELSE 'COMPLETED' END,
                            finished_at = NOW(),
                            failure_reason = (SELECT 'Dead-lettered: ' || string_agg(t.step_key, ', ' ORDER BY t.step_key)
                                              FROM task_executions t
                                              WHERE t.workflow_run_id = r.id AND t.status = 'DEAD_LETTER')
                        WHERE r.id = :runId
                          AND r.status = 'RUNNING'
                          AND NOT EXISTS (SELECT 1 FROM task_executions t
                                          WHERE t.workflow_run_id = r.id
                                            AND t.status IN ('PENDING', 'LEASED', 'BLOCKED'))
                        RETURNING r.status, r.workflow_name, r.failure_reason
                        """)
                .param("runId", runId)
                .query((rs, n) -> new FinishedRun(RunStatus.valueOf(rs.getString("status")),
                        rs.getString("workflow_name"), rs.getString("failure_reason")))
                .optional();
    }

    public String workflowName(UUID runId) {
        return jdbc.sql("SELECT workflow_name FROM workflow_runs WHERE id = :id")
                .param("id", runId)
                .query(String.class)
                .single();
    }

    /** Workflow names of several runs in one query. */
    public Map<UUID, String> workflowNames(Collection<UUID> runIds) {
        Map<UUID, String> names = new HashMap<>();
        jdbc.sql("SELECT id, workflow_name FROM workflow_runs WHERE id = ANY(CAST(:ids AS uuid[]))")
                .param("ids", runIds.stream().distinct().map(UUID::toString).toArray(String[]::new))
                .query((rs, n) -> names.put(uuid(rs, "id"), rs.getString("workflow_name")))
                .list();
        return names;
    }

    public Optional<WorkflowRun> findById(UUID id) {
        return jdbc.sql("SELECT * FROM workflow_runs WHERE id = :id")
                .param("id", id)
                .query(ROW_MAPPER)
                .optional();
    }

    /**
     * Stores one step's output under its step key in the run's shared context (spec 3.3 B, step 2).
     * Other keys are untouched; writing the same key again replaces it.
     *
     * <p>Side effect that matters: this UPDATE takes the run row's lock. Completions of sibling
     * steps therefore serialize here, which is what makes the following unblock check see every
     * sibling's committed status. See {@code DagProgressionService}.
     */
    public int mergeSharedContext(UUID runId, String stepKey, String outputJson) {
        return jdbc.sql("""
                        UPDATE workflow_runs
                        SET shared_context = jsonb_set(
                                shared_context, ARRAY[CAST(:stepKey AS text)], CAST(:outputJson AS jsonb), true)
                        WHERE id = :runId
                        """)
                .param("runId", runId)
                .param("stepKey", stepKey)
                .param("outputJson", outputJson)
                .update();
    }
}
