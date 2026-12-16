package com.chronopulse.server.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.RegisterWorkflowResponse;
import com.chronopulse.api.StepSpec;
import com.chronopulse.api.UpdateScheduleRequest;
import com.chronopulse.api.WorkflowDefinitionView;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;

/**
 * A cron set through {@code PATCH /schedule} is an override: the service's next registration
 * (every restart re-registers) must not replace it with the cron declared in code.
 */
class ScheduleOverrideApiTest extends IntegrationTest {

    @Test
    void aPatchedCronSurvivesReRegistrationOfUnchangedCode() {
        register(Workflows.diamond("etl"), 201);
        patch("etl", new UpdateScheduleRequest("0 30 2 * * *", null));

        RegisterWorkflowResponse restart = register(Workflows.diamond("etl"), 200);

        assertThat(restart.created()).as("a restart with unchanged code is a no-op").isFalse();
        assertThat(restart.version()).isEqualTo(1);
        assertThat(current("etl").cronExpression()).isEqualTo("0 30 2 * * *");
        assertThat(current("etl").nextRunAt()).isNotNull();
    }

    @Test
    void aPatchedEmptyCronSurvivesReRegistration() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);
        patch("etl", new UpdateScheduleRequest("", null));

        register(Workflows.withCron("etl", "0 0 6 * * *"), 200);

        assertThat(current("etl").cronExpression()).as("removing the schedule is an override too").isNull();
        assertThat(current("etl").nextRunAt()).isNull();
    }

    @Test
    void theRegistrationResponseSaysTheServerKeepsTheApiCron() {
        register(Workflows.diamond("etl"), 201);
        patch("etl", new UpdateScheduleRequest("0 30 2 * * *", null));

        RegisterWorkflowResponse restart = register(Workflows.diamond("etl"), 200);

        assertThat(restart.cronOverridden()).isTrue();
        assertThat(restart.cronExpression()).isEqualTo("0 30 2 * * *");
    }

    @Test
    void withoutAPatchTheRunningCronIsTheDeclaredOne() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);

        WorkflowDefinitionView view = current("etl");
        assertThat(view.cronExpression()).isEqualTo("0 0 6 * * *");
        assertThat(view.declaredCron()).isEqualTo("0 0 6 * * *");
        assertThat(view.cronOverridden()).isFalse();
    }

    @Test
    void aNewVersionKeepsTheOverride() {
        register(Workflows.diamond("etl"), 201);
        patch("etl", new UpdateScheduleRequest("0 30 2 * * *", null));

        RegisterWorkflowResponse v2 = register(changedSteps(null), 201);

        assertThat(v2.version()).isEqualTo(2);
        WorkflowDefinitionView view = current("etl");
        assertThat(view.version()).isEqualTo(2);
        assertThat(view.cronExpression()).isEqualTo("0 30 2 * * *");
        assertThat(view.cronOverridden()).isTrue();
        assertThat(view.declaredCron()).isNull();
        assertThat(view.nextRunAt()).as("scheduled from the kept cron").isNotNull();
    }

    @Test
    void aCodeCronChangeWhileOverriddenIsRecordedButNotUsed() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);
        patch("etl", new UpdateScheduleRequest("0 30 2 * * *", null));

        RegisterWorkflowResponse v2 = register(Workflows.withCron("etl", "0 0 7 * * *"), 201);

        assertThat(v2.version()).as("the code really changed").isEqualTo(2);
        WorkflowDefinitionView view = current("etl");
        assertThat(view.cronExpression()).isEqualTo("0 30 2 * * *");
        assertThat(view.declaredCron()).isEqualTo("0 0 7 * * *");
        assertThat(view.cronOverridden()).isTrue();
    }

    @Test
    void deletingTheOverrideRestoresTheCodeCronImmediately() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);
        patch("etl", new UpdateScheduleRequest("*/10 * * * * *", null));

        WorkflowDefinitionView restored = deleteOverride("etl");

        assertThat(restored.cronExpression()).isEqualTo("0 0 6 * * *");
        assertThat(restored.cronOverridden()).isFalse();
        assertThat(restored.nextRunAt()).as("recomputed from the declared cron")
                .isAfter(Instant.now().plus(Duration.ofSeconds(11)));
        assertThat(register(Workflows.withCron("etl", "0 0 6 * * *"), 200).created()).isFalse();
    }

    @Test
    void deletingTheOverrideOfATriggerOnlyWorkflowRemovesTheSchedule() {
        register(Workflows.diamond("etl"), 201);
        patch("etl", new UpdateScheduleRequest("*/10 * * * * *", null));

        WorkflowDefinitionView restored = deleteOverride("etl");

        assertThat(restored.cronExpression()).isNull();
        assertThat(restored.nextRunAt()).isNull();
    }

    @Test
    void deletingWhenNothingIsOverriddenChangesNothing() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);
        WorkflowDefinitionView before = current("etl");

        WorkflowDefinitionView after = deleteOverride("etl");

        assertThat(after).isEqualTo(before);
    }

    @Test
    void deletingTheOverrideOfAPausedWorkflowKeepsItPaused() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);
        patch("etl", new UpdateScheduleRequest("*/10 * * * * *", false));

        WorkflowDefinitionView restored = deleteOverride("etl");

        assertThat(restored.active()).isFalse();
        assertThat(restored.cronExpression()).isEqualTo("0 0 6 * * *");
    }

    @Test
    void pausingAloneLeavesTheOverrideAsItWas() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);
        assertThat(patch("etl", new UpdateScheduleRequest(null, false)).cronOverridden()).isFalse();

        patch("etl", new UpdateScheduleRequest("0 30 2 * * *", null));
        assertThat(patch("etl", new UpdateScheduleRequest(null, true)).cronOverridden()).isTrue();
    }

    @Test
    void aRejectedCronDoesNotSetTheOverride() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);

        http.patch().uri("/api/v1/workflows/etl/schedule").contentType(MediaType.APPLICATION_JSON)
                .body(new UpdateScheduleRequest("not a cron", null)).exchange()
                .expectStatus().isEqualTo(422);

        assertThat(current("etl").cronOverridden()).isFalse();
    }

    @Test
    void deletingTheOverrideOfAnUnknownWorkflowIs404() {
        http.delete().uri("/api/v1/workflows/nope/schedule/override").exchange().expectStatus().isNotFound();
    }

    @Test
    void theDatabaseRejectsARunningCronThatDiffersFromTheDeclaredOneWithoutTheFlag() {
        register(Workflows.withCron("etl", "0 0 6 * * *"), 201);

        assertThatThrownBy(() -> jdbc.sql("UPDATE workflow_definitions SET cron_expression = '0 0 7 * * *'").update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("wf_def_cron_override_consistent");
    }

    private static RegisterWorkflowRequest changedSteps(String cron) {
        return new RegisterWorkflowRequest("etl", "demo-service", "http://localhost:8081", cron, null, null,
                List.of(StepSpec.http("extract"), StepSpec.http("load", "extract")));
    }

    private WorkflowDefinitionView deleteOverride(String name) {
        return http.delete().uri("/api/v1/workflows/{name}/schedule/override", name).exchange()
                .expectStatus().isOk()
                .expectBody(WorkflowDefinitionView.class).returnResult().getResponseBody();
    }

    private RegisterWorkflowResponse register(RegisterWorkflowRequest request, int expectedStatus) {
        return http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(request).exchange()
                .expectStatus().isEqualTo(expectedStatus)
                .expectBody(RegisterWorkflowResponse.class).returnResult().getResponseBody();
    }

    private WorkflowDefinitionView patch(String name, UpdateScheduleRequest request) {
        return http.patch().uri("/api/v1/workflows/{name}/schedule", name).contentType(MediaType.APPLICATION_JSON)
                .body(request).exchange()
                .expectStatus().isOk()
                .expectBody(WorkflowDefinitionView.class).returnResult().getResponseBody();
    }

    private WorkflowDefinitionView current(String name) {
        return http.get().uri("/api/v1/workflows/{name}", name).exchange().expectStatus().isOk()
                .expectBody(WorkflowDefinitionView.class).returnResult().getResponseBody();
    }
}
