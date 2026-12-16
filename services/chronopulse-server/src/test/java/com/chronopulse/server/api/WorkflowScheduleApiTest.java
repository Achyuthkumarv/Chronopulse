package com.chronopulse.server.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.UpdateScheduleRequest;
import com.chronopulse.api.WorkflowDefinitionView;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class WorkflowScheduleApiTest extends IntegrationTest {

    @BeforeEach
    void registerDailyWorkflow() {
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(Workflows.withCron("report", "0 0 6 * * *"))
                .exchange().expectStatus().isCreated();
    }

    @Test
    void changingTheCronRecomputesTheNextRun() {
        WorkflowDefinitionView updated = patch(new UpdateScheduleRequest("*/10 * * * * *", null));

        assertThat(updated.cronExpression()).isEqualTo("*/10 * * * * *");
        assertThat(updated.nextRunAt()).isBetween(Instant.now(), Instant.now().plus(Duration.ofSeconds(11)));
    }

    @Test
    void pausingKeepsTheNextRunAndResumingRecomputesIt() {
        Instant original = current().nextRunAt();

        WorkflowDefinitionView paused = patch(new UpdateScheduleRequest(null, false));
        assertThat(paused.active()).isFalse();
        assertThat(paused.nextRunAt()).isEqualTo(original);

        jdbc.sql("UPDATE workflow_definitions SET next_run_at = NOW() - INTERVAL '3 hours'").update();
        WorkflowDefinitionView resumed = patch(new UpdateScheduleRequest(null, true));
        assertThat(resumed.active()).isTrue();
        assertThat(resumed.nextRunAt()).as("no catch-up for ticks missed while paused").isAfter(Instant.now());
    }

    @Test
    void anEmptyCronMakesTheWorkflowTriggerOnly() {
        WorkflowDefinitionView updated = patch(new UpdateScheduleRequest("", null));

        assertThat(updated.cronExpression()).isNull();
        assertThat(updated.nextRunAt()).isNull();
    }

    @Test
    void anInvalidCronIsRejectedAndNothingChanges() {
        http.patch().uri("/api/v1/workflows/report/schedule").contentType(MediaType.APPLICATION_JSON)
                .body(new UpdateScheduleRequest("0 6 * * *", null))
                .exchange()
                .expectStatus().isEqualTo(422);

        assertThat(current().cronExpression()).isEqualTo("0 0 6 * * *");
    }

    @Test
    void aBodyWithNeitherFieldIsRejectedInsteadOfSilentlyIgnored() {
        // A misspelt field such as "cron" is dropped by JSON binding, leaving both fields null. Answering
        // 200 would look like success while nothing changed.
        String problem = http.patch().uri("/api/v1/workflows/report/schedule").contentType(MediaType.APPLICATION_JSON)
                .body("{\"cron\": \"*/5 * * * * *\"}")
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(problem).contains("cronExpression").contains("isActive");
        assertThat(current().cronExpression()).isEqualTo("0 0 6 * * *");
    }

    private WorkflowDefinitionView patch(UpdateScheduleRequest request) {
        return http.patch().uri("/api/v1/workflows/report/schedule").contentType(MediaType.APPLICATION_JSON)
                .body(request).exchange()
                .expectStatus().isOk()
                .expectBody(WorkflowDefinitionView.class).returnResult().getResponseBody();
    }

    private WorkflowDefinitionView current() {
        return http.get().uri("/api/v1/workflows/report").exchange().expectStatus().isOk()
                .expectBody(WorkflowDefinitionView.class).returnResult().getResponseBody();
    }
}
