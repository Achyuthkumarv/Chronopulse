package com.chronopulse.server.repository;

import com.chronopulse.server.domain.NewTask;
import com.chronopulse.server.domain.TaskExecution;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL for {@code task_executions}. Every statement here is a single round trip, and the two that
 * the engine depends on ({@link #leaseBatch} and {@link #complete}) are spec section 3.3 verbatim.
 */
@Repository
public class TaskExecutionRepository {

    private final JdbcClient jdbc;

    public TaskExecutionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Claims up to {@code limit} due PENDING tasks for one worker (spec 3.3 A).
     *
     * <p>{@code FOR UPDATE SKIP LOCKED} is what makes this lock-free between workers: rows another
     * transaction is already claiming are skipped instead of waited for, so concurrent workers get
     * disjoint batches. Bumping {@code fencing_token} gives this lease an identity that any later
     * result must quote. The whole claim is one statement; {@code RETURNING} hands back the rows.
     */
    public List<TaskExecution> leaseBatch(String workerId, int limit, int leaseSeconds) {
        return jdbc.sql("""
                        WITH next_tasks AS (
                            SELECT id
                            FROM task_executions
                            WHERE status = 'PENDING'
                              AND scheduled_at <= NOW()
                            ORDER BY scheduled_at ASC
                            LIMIT :limit
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE task_executions t
                        SET status = 'LEASED',
                            worker_id = :workerId,
                            lease_expires_at = NOW() + (:leaseSeconds * INTERVAL '1 second'),
                            fencing_token = t.fencing_token + 1,
                            attempt_count = t.attempt_count + 1,
                            started_at = NOW()
                        FROM next_tasks
                        WHERE t.id = next_tasks.id
                        RETURNING t.*
                        """)
                .param("limit", limit)
                .param("workerId", workerId)
                .param("leaseSeconds", leaseSeconds)
                .query(TaskExecutionRowMapper.INSTANCE)
                .list();
    }

    /**
     * Marks a leased task COMPLETED, guarded by its fencing token (spec 3.3 B, step 1).
     *
     * @return 1 on success; 0 when the token is stale or the task is no longer LEASED, in which
     *     case nothing changed and the caller must discard the result
     */
    public int complete(UUID taskId, long fencingToken, String outputJson) {
        return jdbc.sql("""
                        UPDATE task_executions
                        SET status = 'COMPLETED',
                            output_payload = CAST(:outputJson AS jsonb),
                            finished_at = NOW(),
                            lease_expires_at = NULL
                        WHERE id = :taskId
                          AND fencing_token = :fencingToken
                          AND status = 'LEASED'
                        """)
                .param("taskId", taskId)
                .param("fencingToken", fencingToken)
                .param("outputJson", outputJson)
                .update();
    }

    /**
     * Returns a failed attempt to PENDING after {@code delay}, recording why it failed. Guarded by the
     * fencing token exactly like {@link #complete}.
     *
     * @return 1 on success, 0 when the token is stale or the task is no longer LEASED
     */
    public int rescheduleAfterFailure(UUID taskId, long fencingToken, String error, String stackTrace,
                                      Duration delay) {
        return jdbc.sql("""
                        UPDATE task_executions
                        SET status = 'PENDING',
                            scheduled_at = NOW() + make_interval(secs => :delaySeconds),
                            worker_id = NULL,
                            lease_expires_at = NULL,
                            last_error = :error,
                            last_stack_trace = :stackTrace
                        WHERE id = :taskId
                          AND fencing_token = :fencingToken
                          AND status = 'LEASED'
                        """)
                .param("taskId", taskId)
                .param("fencingToken", fencingToken)
                .param("error", error)
                .param("stackTrace", stackTrace)
                .param("delaySeconds", delay.toMillis() / 1000.0)
                .update();
    }

    /**
     * Gives up on a task whose last attempt failed: DEAD_LETTER, guarded like {@link #complete}.
     *
     * @return 1 on success, 0 when the token is stale or the task is no longer LEASED
     */
    public int deadLetter(UUID taskId, long fencingToken, String error, String stackTrace) {
        return jdbc.sql("""
                        UPDATE task_executions
                        SET status = 'DEAD_LETTER',
                            finished_at = NOW(),
                            lease_expires_at = NULL,
                            last_error = :error,
                            last_stack_trace = :stackTrace
                        WHERE id = :taskId
                          AND fencing_token = :fencingToken
                          AND status = 'LEASED'
                        """)
                .param("taskId", taskId)
                .param("fencingToken", fencingToken)
                .param("error", error)
                .param("stackTrace", stackTrace)
                .update();
    }

    /** A task whose lease ran out, as returned by the reaper's queries. */
    public record ExpiredTask(UUID id, UUID workflowRunId, String stepKey, String workerId, int attemptCount,
                              Instant attemptStartedAt) {
    }

    private static final org.springframework.jdbc.core.RowMapper<ExpiredTask> EXPIRED = (rs, n) -> new ExpiredTask(
            JdbcRows.uuid(rs, "id"), JdbcRows.uuid(rs, "workflow_run_id"), rs.getString("step_key"),
            rs.getString("old_worker_id"), rs.getInt("attempt_count"), JdbcRows.instant(rs, "started_at"));

    /** A task that {@link #skipDescendantsOfFailed} skipped. */
    public record SkippedTask(UUID id, String stepKey) {
    }

    /**
     * Lease reaper, part 1: expired leases that still have retries left go back to PENDING after an
     * exponential backoff with jitter, computed in SQL from each row's own attempt count.
     *
     * <p>The rows are claimed with SKIP LOCKED, so several reapers (one per server instance) split
     * the work instead of queueing behind each other. In a SET clause every expression sees the
     * row's old values, which is why {@code worker_id} can still be quoted in the error.
     */
    public List<ExpiredTask> requeueExpiredLeases(int limit, double baseSeconds, double capSeconds, double jitter) {
        return jdbc.sql("""
                        WITH expired AS (
                            SELECT id, worker_id FROM task_executions
                            WHERE status = 'LEASED' AND lease_expires_at < NOW() AND attempt_count <= max_retries
                            ORDER BY lease_expires_at
                            LIMIT :limit
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE task_executions t
                        SET status = 'PENDING',
                            last_error = 'Lease expired: worker ' || COALESCE(t.worker_id, '?')
                                         || ' stopped reporting on attempt ' || t.attempt_count,
                            last_stack_trace = NULL,
                            worker_id = NULL,
                            lease_expires_at = NULL,
                            scheduled_at = NOW() + make_interval(secs => LEAST(:capSeconds,
                                :baseSeconds * power(2, t.attempt_count - 1) * (1 + (random() * 2 - 1) * :jitter)))
                        FROM expired
                        WHERE t.id = expired.id
                        RETURNING t.id, t.workflow_run_id, t.step_key, expired.worker_id AS old_worker_id,
                                  t.attempt_count, t.started_at
                        """)
                .param("limit", limit)
                .param("baseSeconds", baseSeconds)
                .param("capSeconds", capSeconds)
                .param("jitter", jitter)
                .query(EXPIRED)
                .list();
    }

    /** Lease reaper, part 2: expired leases on their final attempt are dead-lettered. */
    public List<ExpiredTask> deadLetterExpiredLeases(int limit) {
        return jdbc.sql("""
                        WITH expired AS (
                            SELECT id FROM task_executions
                            WHERE status = 'LEASED' AND lease_expires_at < NOW() AND attempt_count > max_retries
                            ORDER BY lease_expires_at
                            LIMIT :limit
                            FOR UPDATE SKIP LOCKED
                        )
                        UPDATE task_executions t
                        SET status = 'DEAD_LETTER',
                            finished_at = NOW(),
                            last_error = 'Lease expired on the final attempt: worker ' || COALESCE(t.worker_id, '?')
                                         || ' stopped reporting',
                            last_stack_trace = NULL,
                            lease_expires_at = NULL
                        FROM expired
                        WHERE t.id = expired.id
                        RETURNING t.id, t.workflow_run_id, t.step_key, t.worker_id AS old_worker_id,
                                  t.attempt_count, t.started_at
                        """)
                .param("limit", limit)
                .query(EXPIRED)
                .list();
    }

    /**
     * Heartbeat: pushes out the lease of every (task, token) pair that is still LEASED under exactly
     * that token, in one statement.
     *
     * <p>It does not check {@code lease_expires_at}: a lease that has run out but has not been
     * reclaimed yet is renewed. The worker has just proven it is alive and nobody else holds the task,
     * so continuing avoids a needless duplicate run. Correctness never depended on the expiry instant;
     * it depends on the fencing token, which changes the moment the reaper does act.
     *
     * @return the ids whose lease was extended; any id missing was reclaimed or already finished
     */
    public List<UUID> extendLeases(Map<UUID, Long> leases, int leaseSeconds) {
        String[] ids = leases.keySet().stream().map(UUID::toString).toArray(String[]::new);
        Long[] tokens = leases.keySet().stream().map(leases::get).toArray(Long[]::new);
        return jdbc.sql("""
                        UPDATE task_executions t
                        SET lease_expires_at = NOW() + make_interval(secs => :leaseSeconds)
                        FROM unnest(CAST(:ids AS uuid[]), CAST(:tokens AS bigint[])) AS h(id, token)
                        WHERE t.id = h.id
                          AND t.fencing_token = h.token
                          AND t.status = 'LEASED'
                        RETURNING t.id
                        """)
                .param("ids", ids)
                .param("tokens", tokens)
                .param("leaseSeconds", leaseSeconds)
                .query(UUID.class)
                .list();
    }

    /**
     * Gives a Kafka command time to be picked up (B1 in plan/phase-11): after a successful publish the
     * lease runs until {@code NOW() + timeoutMs}, unless a service has already pushed it further.
     * Guarded by the fencing token like every other write; 0 rows means the attempt is already over.
     */
    public int holdForPickup(UUID taskId, long fencingToken, long timeoutMs) {
        return jdbc.sql("""
                        UPDATE task_executions
                        SET lease_expires_at = GREATEST(lease_expires_at, NOW() + make_interval(secs => :seconds))
                        WHERE id = :taskId AND fencing_token = :fencingToken AND status = 'LEASED'
                        """)
                .param("taskId", taskId)
                .param("fencingToken", fencingToken)
                .param("seconds", timeoutMs / 1000.0)
                .update();
    }

    /** Heartbeat for one task (the HTTP heartbeat API). Empty when the lease is not current. */
    public Optional<Instant> extendLease(UUID taskId, long fencingToken, int leaseSeconds) {
        return jdbc.sql("""
                        UPDATE task_executions
                        SET lease_expires_at = NOW() + make_interval(secs => :leaseSeconds)
                        WHERE id = :taskId AND fencing_token = :fencingToken AND status = 'LEASED'
                        RETURNING lease_expires_at
                        """)
                .param("taskId", taskId)
                .param("fencingToken", fencingToken)
                .param("leaseSeconds", leaseSeconds)
                .query((rs, n) -> JdbcRows.instant(rs, "lease_expires_at"))
                .optional();
    }

    /**
     * Marks every BLOCKED task downstream of a DEAD_LETTER or SKIPPED task as SKIPPED: they can
     * never run. A recursive CTE walks the DAG from the failed steps to all their descendants in a
     * single statement; UNION (not UNION ALL) drops repeats, so it terminates on any DAG.
     *
     * @return the tasks that were skipped
     */
    public List<SkippedTask> skipDescendantsOfFailed(UUID runId) {
        return jdbc.sql("""
                        WITH RECURSIVE doomed(step_key) AS (
                            SELECT step_key FROM task_executions
                            WHERE workflow_run_id = :runId AND status IN ('DEAD_LETTER', 'SKIPPED')
                            UNION
                            SELECT t.step_key
                            FROM task_executions t
                            JOIN doomed d ON d.step_key = ANY(t.depends_on)
                            WHERE t.workflow_run_id = :runId
                        )
                        UPDATE task_executions
                        SET status = 'SKIPPED',
                            finished_at = NOW(),
                            last_error = 'Skipped: an upstream step failed'
                        WHERE workflow_run_id = :runId
                          AND status = 'BLOCKED'
                          AND step_key IN (SELECT step_key FROM doomed)
                        RETURNING id, step_key
                        """)
                .param("runId", runId)
                .query((rs, n) -> new SkippedTask(JdbcRows.uuid(rs, "id"), rs.getString("step_key")))
                .list();
    }

    /** A task that {@link #cancelUnfinished} cancelled, with the status it had. */
    public record CancelledTask(UUID id, String stepKey, String previousStatus) {
    }

    /**
     * Cancels every task of the run that has not finished: BLOCKED, PENDING and LEASED become
     * CANCELLED. The fencing token goes up by one, so a worker still running a LEASED task holds a
     * token that no longer matches: its result, failure or heartbeat gets a 409 and changes nothing.
     * Finished tasks (COMPLETED, DEAD_LETTER, SKIPPED) keep their status.
     *
     * @return the tasks that were cancelled
     */
    public List<CancelledTask> cancelUnfinished(UUID runId) {
        return jdbc.sql("""
                        UPDATE task_executions t
                        SET status = 'CANCELLED',
                            fencing_token = t.fencing_token + 1,
                            lease_expires_at = NULL,
                            finished_at = NOW(),
                            last_error = 'Cancelled'
                        FROM (SELECT id, status FROM task_executions
                              WHERE workflow_run_id = :runId AND status IN ('BLOCKED', 'PENDING', 'LEASED')
                              FOR UPDATE) before
                        WHERE t.id = before.id
                        RETURNING t.id, t.step_key, before.status
                        """)
                .param("runId", runId)
                .query((rs, n) -> new CancelledTask(JdbcRows.uuid(rs, "id"), rs.getString("step_key"),
                        rs.getString("status")))
                .list();
    }

    /** A task that {@link #unblockDependents} moved from BLOCKED to PENDING. */
    public record UnblockedTask(UUID id, String stepKey) {
    }

    /**
     * Moves every BLOCKED task of the run whose dependencies are all COMPLETED to PENDING
     * (spec 3.3 B, step 3).
     *
     * @return the tasks that were unblocked, so each can get a TASK_UNBLOCKED event
     */
    public List<UnblockedTask> unblockDependents(UUID runId) {
        return jdbc.sql("""
                        UPDATE task_executions t
                        SET status = 'PENDING',
                            scheduled_at = NOW()
                        WHERE t.workflow_run_id = :runId
                          AND t.status = 'BLOCKED'
                          AND NOT EXISTS (
                              SELECT 1 FROM task_executions dep
                              WHERE dep.workflow_run_id = t.workflow_run_id
                                AND dep.step_key = ANY(t.depends_on)
                                AND dep.status <> 'COMPLETED'
                          )
                        RETURNING t.id, t.step_key
                        """)
                .param("runId", runId)
                .query((rs, n) -> new UnblockedTask(JdbcRows.uuid(rs, "id"), rs.getString("step_key")))
                .list();
    }

    public Optional<TaskExecution> findById(UUID id) {
        return jdbc.sql("SELECT * FROM task_executions WHERE id = :id")
                .param("id", id)
                .query(TaskExecutionRowMapper.INSTANCE)
                .optional();
    }

    public List<TaskExecution> findByRunId(UUID runId) {
        return jdbc.sql("""
                        SELECT * FROM task_executions
                        WHERE workflow_run_id = :runId
                        ORDER BY scheduled_at, step_key
                        """)
                .param("runId", runId)
                .query(TaskExecutionRowMapper.INSTANCE)
                .list();
    }

    /** Inserts one task and returns its generated id. */
    public UUID insert(NewTask task) {
        return jdbc.sql("""
                        INSERT INTO task_executions (
                            workflow_run_id, step_key, execution_mode, target_endpoint, depends_on,
                            input_payload, status, max_retries, timeout_ms, scheduled_at)
                        VALUES (
                            :runId, :stepKey, :mode, :target, :dependsOn,
                            CAST(:input AS jsonb), :status, :maxRetries, :timeoutMs, COALESCE(CAST(:scheduledAt AS timestamptz), NOW()))
                        RETURNING id
                        """)
                .param("runId", task.workflowRunId())
                .param("stepKey", task.stepKey())
                .param("mode", task.executionMode().name())
                .param("target", task.targetEndpoint())
                .param("dependsOn", task.dependsOn().toArray(String[]::new))
                .param("input", task.inputPayload())
                .param("status", task.status().name())
                .param("maxRetries", task.maxRetries())
                .param("timeoutMs", task.timeoutMs())
                .param("scheduledAt", JdbcRows.timestamp(task.scheduledAt()))
                .query(UUID.class)
                .single();
    }

    /** Inserts tasks one by one. DAGs are small, and callers wrap this in their transaction. */
    public List<UUID> insertAll(List<NewTask> tasks) {
        return tasks.stream().map(this::insert).toList();
    }
}
