package com.chronopulse.server.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;

import com.chronopulse.api.TriggerRunRequest;
import com.chronopulse.api.TriggerRunResponse;
import com.chronopulse.api.WorkflowRunView;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** "Run at Friday 15:00" and "run in 10 minutes" (plan/phase-11, 11d). */
class DelayedRunApiTest extends IntegrationTest {

    @BeforeEach
    void registerWorkflow() {
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(Workflows.diamond("etl")).exchange().expectStatus().isCreated();
    }

    @Test
    void aDelayedRunIsNotLeasedBeforeItsStartTimeAndIsLeasedAfter() {
        Instant runAt = Instant.now().plusSeconds(3).truncatedTo(ChronoUnit.MILLIS);

        TriggerRunResponse triggered = trigger(new TriggerRunRequest(Map.of(), runAt, null), 202);

        assertThat(triggered.startsAt()).isEqualTo(runAt);
        WorkflowRunView waiting = getRun(triggered);
        assertThat(waiting.status()).isEqualTo("RUNNING");
        assertThat(waiting.scheduledFor()).as("shown as 'waiting until'").isEqualTo(runAt);
        assertThat(waiting.startedAt()).isEqualTo(runAt);
        assertThat(taskRepository.leaseBatch("worker-1", 10, 30)).as("not due yet").isEmpty();

        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
            List<TaskExecution> leased = taskRepository.leaseBatch("worker-1", 10, 30);
            assertThat(leased).extracting(TaskExecution::stepKey).containsExactly("extract");
        });
        assertThat(getRun(triggered).scheduledFor()).as("started: no longer waiting").isNull();
    }

    @Test
    void aDelayIsAnIsoDurationFromNow() {
        Instant before = Instant.now();

        TriggerRunResponse triggered = http.post().uri("/api/v1/workflows/etl/trigger")
                .contentType(MediaType.APPLICATION_JSON).body("{\"delay\": \"PT10M\"}")
                .exchange().expectStatus().isAccepted()
                .expectBody(TriggerRunResponse.class).returnResult().getResponseBody();

        assertThat(triggered.startsAt()).isCloseTo(before.plus(Duration.ofMinutes(10)), within(5, ChronoUnit.SECONDS));
        assertThat(jdbc.sql("SELECT scheduled_at > NOW() + interval '9 minutes' FROM task_executions WHERE step_key = 'extract'")
                .query(Boolean.class).single()).as("the root task is due in 10 minutes").isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM task_executions WHERE status = 'BLOCKED'")
                .query(Integer.class).single()).as("the rest waits as usual").isEqualTo(3);
    }

    @Test
    void aStartTimeInThePastMeansNow() {
        TriggerRunResponse triggered = trigger(new TriggerRunRequest(Map.of(), Instant.now().minusSeconds(3600), null), 202);

        assertThat(triggered.startsAt()).isCloseTo(Instant.now(), within(5, ChronoUnit.SECONDS));
        assertThat(getRun(triggered).scheduledFor()).isNull();
        assertThat(taskRepository.leaseBatch("worker-1", 10, 30)).hasSize(1);
    }

    @Test
    void impossibleStartTimesAre422() {
        Instant now = Instant.now();
        rejected(new TriggerRunRequest(Map.of(), now.plus(Duration.ofDays(400)), null), "at most 366 days");
        rejected(new TriggerRunRequest(Map.of(), now.plusSeconds(60), Duration.ofMinutes(1)), "not both");
        rejected(new TriggerRunRequest(Map.of(), null, Duration.ofMinutes(-1)), "negative");

        assertThat(jdbc.sql("SELECT count(*) FROM workflow_runs").query(Integer.class).single()).isZero();
    }

    @Test
    void bookingTheSameDelayedRunTwiceWithOneKeyCreatesOneRun() {
        Instant runAt = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MILLIS);
        TriggerRunRequest request = new TriggerRunRequest(Map.of(), runAt, null);

        TriggerRunResponse first = trigger(request, "friday-report", 202);
        TriggerRunResponse again = trigger(request, "friday-report", 200);

        assertThat(again.runId()).isEqualTo(first.runId());
        assertThat(again.startsAt()).isEqualTo(runAt);
    }

    private TriggerRunResponse trigger(TriggerRunRequest request, int expectedStatus) {
        return trigger(request, null, expectedStatus);
    }

    private TriggerRunResponse trigger(TriggerRunRequest request, String idempotencyKey, int expectedStatus) {
        var call = http.post().uri("/api/v1/workflows/etl/trigger").contentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            call = call.header("Idempotency-Key", idempotencyKey);
        }
        return call.body(request).exchange().expectStatus().isEqualTo(expectedStatus)
                .expectBody(TriggerRunResponse.class).returnResult().getResponseBody();
    }

    private void rejected(TriggerRunRequest request, String detailPart) {
        http.post().uri("/api/v1/workflows/etl/trigger").contentType(MediaType.APPLICATION_JSON).body(request)
                .exchange().expectStatus().isEqualTo(422)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Invalid trigger")
                .jsonPath("$.detail").value(String.class, d -> assertThat(d).contains(detailPart));
    }

    private WorkflowRunView getRun(TriggerRunResponse triggered) {
        return http.get().uri("/api/v1/runs/" + triggered.runId()).exchange().expectStatus().isOk()
                .expectBody(WorkflowRunView.class).returnResult().getResponseBody();
    }
}
