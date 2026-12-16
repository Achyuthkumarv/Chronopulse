package com.chronopulse.server.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.StepSpec;
import com.chronopulse.api.TaskCallbackRequest;
import com.chronopulse.api.TaskHeartbeatRequest;
import com.chronopulse.api.TaskView;
import com.chronopulse.api.TriggerRunResponse;
import com.chronopulse.api.WorkflowRunView;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** POST /api/v1/runs/{id}/cancel (plan/phase-11, 11d). */
class CancelRunApiTest extends IntegrationTest {

    private UUID runId;
    private Map<String, TaskExecution> leased;

    /**
     * A run with a task in every state: done COMPLETED, busy LEASED, waiting PENDING, later BLOCKED.
     */
    @BeforeEach
    void runWithEveryTaskState() {
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(Workflows.withSteps("mix", List.of(StepSpec.http("done"), StepSpec.http("busy"),
                        StepSpec.http("waiting"), StepSpec.http("later", "busy"))))
                .exchange().expectStatus().isCreated();
        runId = http.post().uri("/api/v1/workflows/mix/trigger").exchange().expectStatus().isAccepted()
                .expectBody(TriggerRunResponse.class).returnResult().getResponseBody().runId();
        leased = taskRepository.leaseBatch("worker-1", 10, 30).stream()
                .collect(Collectors.toMap(TaskExecution::stepKey, Function.identity()));
        callback(leased.get("done"), TaskCallbackRequest.succeeded(leased.get("done").fencingToken(), Map.of()), 200);
        jdbc.sql("UPDATE task_executions SET status = 'PENDING', worker_id = NULL, lease_expires_at = NULL "
                + "WHERE step_key = 'waiting'").update();
        jdbc.sql("DELETE FROM outbox_events").update();
    }

    @Test
    void cancellingStopsEveryUnfinishedTaskAndKeepsFinishedOnes() {
        WorkflowRunView run = cancel(runId, 200);

        assertThat(run.status()).isEqualTo("CANCELLED");
        assertThat(run.finishedAt()).isNotNull();
        Map<String, String> statuses = run.tasks().stream().collect(Collectors.toMap(TaskView::stepKey, TaskView::status));
        assertThat(statuses).containsExactlyInAnyOrderEntriesOf(Map.of(
                "done", "COMPLETED", "busy", "CANCELLED", "waiting", "CANCELLED", "later", "CANCELLED"));
        assertThat(taskRepository.leaseBatch("worker-1", 10, 30)).as("nothing left to lease").isEmpty();

        assertThat(jdbc.sql("SELECT event_type FROM outbox_events ORDER BY id").query(String.class).list())
                .containsExactlyInAnyOrder("TASK_CANCELLED", "TASK_CANCELLED", "TASK_CANCELLED", "RUN_CANCELLED");
    }

    @Test
    void aLateResultFromAStepThatWasRunningIsRefused() {
        TaskExecution busy = leased.get("busy");
        cancel(runId, 200);

        callback(busy, TaskCallbackRequest.succeeded(busy.fencingToken(), Map.of("late", true)), 409);
        http.post().uri("/api/v1/tasks/" + busy.id() + "/heartbeat").contentType(MediaType.APPLICATION_JSON)
                .body(new TaskHeartbeatRequest(busy.fencingToken())).exchange().expectStatus().isEqualTo(409);

        WorkflowRunView run = http.get().uri("/api/v1/runs/" + runId).exchange().expectStatus().isOk()
                .expectBody(WorkflowRunView.class).returnResult().getResponseBody();
        assertThat(run.status()).isEqualTo("CANCELLED");
        assertThat(run.sharedContext()).as("the late output was not stored").doesNotContainKey("busy");
    }

    @Test
    void aFinishedRunCannotBeCancelled() {
        cancel(runId, 200);

        cancel(runId, 409); // already cancelled

        jdbc.sql("UPDATE workflow_runs SET status = 'COMPLETED' WHERE id = :id").param("id", runId).update();
        cancel(runId, 409);
        cancel(UUID.randomUUID(), 404);
    }

    private WorkflowRunView cancel(UUID id, int expectedStatus) {
        var response = http.post().uri("/api/v1/runs/" + id + "/cancel").exchange().expectStatus()
                .isEqualTo(expectedStatus);
        return expectedStatus == 200
                ? response.expectBody(WorkflowRunView.class).returnResult().getResponseBody()
                : null;
    }

    private void callback(TaskExecution task, TaskCallbackRequest request, int expectedStatus) {
        http.post().uri("/api/v1/tasks/" + task.id() + "/callback").contentType(MediaType.APPLICATION_JSON)
                .body(request).exchange().expectStatus().isEqualTo(expectedStatus);
    }
}
