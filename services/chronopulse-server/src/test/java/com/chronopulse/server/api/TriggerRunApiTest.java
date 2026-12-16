package com.chronopulse.server.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.RunSummaryView;
import com.chronopulse.api.TaskView;
import com.chronopulse.api.TriggerRunRequest;
import com.chronopulse.api.TriggerRunResponse;
import com.chronopulse.api.UpdateScheduleRequest;
import com.chronopulse.api.WorkflowRunView;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;

class TriggerRunApiTest extends IntegrationTest {

    @Test
    void triggerCreatesARunWithRootsPendingAndEverythingElseBlocked() {
        register(Workflows.diamond("etl"));

        TriggerRunResponse triggered = http.post().uri("/api/v1/workflows/etl/trigger")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new TriggerRunRequest(Map.of("date", "2026-11-23")))
                .exchange()
                .expectStatus().isAccepted()
                .expectHeader().valueMatches("Location", "/api/v1/runs/[0-9a-f-]{36}")
                .expectBody(TriggerRunResponse.class).returnResult().getResponseBody();

        assertThat(triggered.deduplicated()).isFalse();
        WorkflowRunView run = getRun(triggered.runId());
        assertThat(run.status()).isEqualTo("RUNNING");
        Map<String, TaskView> tasks = run.tasks().stream()
                .collect(Collectors.toMap(TaskView::stepKey, Function.identity()));
        assertThat(tasks).containsOnlyKeys("extract", "left", "right", "join");
        assertThat(tasks.get("extract").status()).isEqualTo("PENDING");
        assertThat(tasks.get("extract").input()).containsEntry("date", "2026-11-23");
        assertThat(tasks.get("join").status()).isEqualTo("BLOCKED");
        assertThat(tasks.get("join").dependsOn()).containsExactly("left", "right");
        assertThat(tasks.get("join").input()).as("non-root steps read upstream output from the context").isEmpty();
        assertThat(tasks.get("left").maxRetries()).as("inherited from the workflow").isEqualTo(3);
        assertThat(run.sharedContext()).isEmpty();
        assertThat(jdbc.sql("SELECT target_endpoint FROM task_executions WHERE step_key = 'extract'")
                .query(String.class).single()).isEqualTo("http://localhost:8081/chronopulse/execute");
    }

    @Test
    void theSameIdempotencyKeyReturnsTheFirstRun() {
        register(Workflows.diamond("etl"));

        TriggerRunResponse first = trigger("etl", "settle-2026-11-23", 202);
        TriggerRunResponse second = trigger("etl", "settle-2026-11-23", 200);

        assertThat(second.runId()).isEqualTo(first.runId());
        assertThat(second.deduplicated()).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM workflow_runs").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM task_executions").query(Integer.class).single()).isEqualTo(4);
    }

    @Test
    void anIdempotencyKeyBelongsToOneWorkflow() {
        register(Workflows.diamond("etl"));
        register(Workflows.diamond("other"));
        trigger("etl", "shared-key", 202);

        http.post().uri("/api/v1/workflows/other/trigger").header("Idempotency-Key", "shared-key")
                .exchange()
                .expectStatus().isEqualTo(409);
    }

    @Test
    void unknownWorkflowsAndRunsAre404() {
        http.post().uri("/api/v1/workflows/missing/trigger").exchange().expectStatus().isNotFound();
        http.get().uri("/api/v1/runs/" + UUID.randomUUID()).exchange().expectStatus().isNotFound();
        http.get().uri("/api/v1/workflows/missing/runs").exchange().expectStatus().isNotFound();
    }

    @Test
    void aPausedWorkflowRejectsTriggersUntilResumed() {
        register(Workflows.diamond("etl"));
        patchSchedule("etl", new UpdateScheduleRequest(null, false));

        http.post().uri("/api/v1/workflows/etl/trigger").exchange().expectStatus().isEqualTo(409);

        patchSchedule("etl", new UpdateScheduleRequest(null, true));
        trigger("etl", null, 202);
    }

    @Test
    void listsRecentRunsNewestFirst() {
        register(Workflows.diamond("etl"));
        UUID first = trigger("etl", null, 202).runId();
        UUID second = trigger("etl", null, 202).runId();

        List<RunSummaryView> runs = http.get().uri("/api/v1/workflows/etl/runs?limit=10").exchange()
                .expectStatus().isOk()
                .expectBody(new ParameterizedTypeReference<List<RunSummaryView>>() {
                }).returnResult().getResponseBody();

        assertThat(runs).extracting(RunSummaryView::id).containsExactly(second, first);
    }

    private void register(RegisterWorkflowRequest request) {
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON).body(request)
                .exchange().expectStatus().isCreated();
    }

    private TriggerRunResponse trigger(String name, String idempotencyKey, int expectedStatus) {
        var request = http.post().uri("/api/v1/workflows/" + name + "/trigger");
        if (idempotencyKey != null) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }
        return request.exchange().expectStatus().isEqualTo(expectedStatus)
                .expectBody(TriggerRunResponse.class).returnResult().getResponseBody();
    }

    private void patchSchedule(String name, UpdateScheduleRequest request) {
        http.patch().uri("/api/v1/workflows/" + name + "/schedule").contentType(MediaType.APPLICATION_JSON)
                .body(request).exchange().expectStatus().isOk();
    }

    private WorkflowRunView getRun(UUID runId) {
        return http.get().uri("/api/v1/runs/" + runId).exchange().expectStatus().isOk()
                .expectBody(WorkflowRunView.class).returnResult().getResponseBody();
    }
}
