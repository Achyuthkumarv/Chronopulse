package com.chronopulse.server.support;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.server.domain.NewRun;
import com.chronopulse.server.domain.NewTask;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Builds runs with a given DAG shape directly in the database, bypassing the (later) API. */
public final class DagFixtures {

    private final JdbcClient jdbc;
    private final TaskExecutionRepository tasks;
    private final WorkflowRunRepository runs;

    DagFixtures(JdbcClient jdbc, TaskExecutionRepository tasks, WorkflowRunRepository runs) {
        this.jdbc = jdbc;
        this.tasks = tasks;
        this.runs = runs;
    }

    /** A -> B, A -> C, (B, C) -> D. */
    public static Map<String, List<String>> diamond() {
        Map<String, List<String>> dag = new LinkedHashMap<>();
        dag.put("A", List.of());
        dag.put("B", List.of("A"));
        dag.put("C", List.of("A"));
        dag.put("D", List.of("B", "C"));
        return dag;
    }

    /** {@code count} independent root tasks named step-01, step-02, ... */
    public static Map<String, List<String>> independentRoots(int count) {
        Map<String, List<String>> dag = new LinkedHashMap<>();
        IntStream.rangeClosed(1, count).forEach(i -> dag.put("step-%02d".formatted(i), List.of()));
        return dag;
    }

    /**
     * Inserts a definition, a RUNNING run, and one task per entry of {@code dag}
     * (step key to its dependencies): roots PENDING, everything else BLOCKED.
     */
    public UUID createRun(Map<String, List<String>> dag) {
        String name = "wf-" + UUID.randomUUID();
        UUID definitionId = jdbc.sql("""
                        INSERT INTO workflow_definitions (workflow_name, owner_service, steps_definition)
                        VALUES (:name, 'test-service', CAST('[]' AS jsonb))
                        RETURNING id
                        """)
                .param("name", name)
                .query(UUID.class)
                .single();
        UUID runId = runs.insert(new NewRun(definitionId, name, null));
        dag.forEach((stepKey, dependsOn) -> tasks.insert(new NewTask(
                runId, stepKey, ExecutionMode.HTTP_CALLBACK, "http://localhost:9/unused", dependsOn, "{}",
                dependsOn.isEmpty() ? TaskStatus.PENDING : TaskStatus.BLOCKED, 3, 30_000)));
        return runId;
    }

    public TaskExecution task(UUID runId, String stepKey) {
        return tasks.findByRunId(runId).stream()
                .filter(t -> t.stepKey().equals(stepKey))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no step " + stepKey + " in run " + runId));
    }

    public TaskStatus statusOf(UUID runId, String stepKey) {
        return task(runId, stepKey).status();
    }

    public Map<String, TaskStatus> statuses(UUID runId) {
        Map<String, TaskStatus> result = new LinkedHashMap<>();
        tasks.findByRunId(runId).forEach(t -> result.put(t.stepKey(), t.status()));
        return result;
    }

    public String sharedContext(UUID runId) {
        return runs.findById(runId).orElseThrow().sharedContext();
    }

    public void setMaxRetries(UUID runId, String stepKey, int maxRetries) {
        jdbc.sql("UPDATE task_executions SET max_retries = :m WHERE workflow_run_id = :run AND step_key = :step")
                .param("m", maxRetries).param("run", runId).param("step", stepKey).update();
    }

    /** Pretends the worker holding this lease went silent: the lease ran out a moment ago. */
    public void expireLease(UUID taskId) {
        jdbc.sql("UPDATE task_executions SET lease_expires_at = NOW() - INTERVAL '1 second' WHERE id = :id")
                .param("id", taskId).update();
    }

    /** Skips a retry backoff: the task is due right now. */
    public void makeDueNow(UUID taskId) {
        jdbc.sql("UPDATE task_executions SET scheduled_at = NOW() - INTERVAL '1 second' WHERE id = :id")
                .param("id", taskId).update();
    }

    public com.chronopulse.server.domain.WorkflowRun run(UUID runId) {
        return runs.findById(runId).orElseThrow();
    }

    /** Moves a task's scheduled time relative to now, e.g. to put it in the future. */
    public void scheduleIn(UUID taskId, int seconds) {
        jdbc.sql("UPDATE task_executions SET scheduled_at = NOW() + make_interval(secs => :s) WHERE id = :id")
                .param("s", seconds)
                .param("id", taskId)
                .update();
    }
}
