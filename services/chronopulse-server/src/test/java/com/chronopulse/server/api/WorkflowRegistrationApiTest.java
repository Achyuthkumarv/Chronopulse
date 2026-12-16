package com.chronopulse.server.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.RegisterWorkflowResponse;
import com.chronopulse.api.StepSpec;
import com.chronopulse.api.WorkflowDefinitionView;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class WorkflowRegistrationApiTest extends IntegrationTest {

    @Test
    void registersVersionOneAndSchedulesTheFirstCronTick() {
        RegisterWorkflowResponse response = register(Workflows.withCron("nightly", "0 0 2 * * *"), 201);

        assertThat(response.version()).isEqualTo(1);
        assertThat(response.active()).isTrue();
        assertThat(response.created()).isTrue();
        assertThat(response.nextRunAt()).isAfter(Instant.now()).isBefore(Instant.now().plus(1, ChronoUnit.DAYS));
    }

    @Test
    void triggerOnlyWorkflowsHaveNoNextRun() {
        assertThat(register(Workflows.diamond("on-demand"), 201).nextRunAt()).isNull();
    }

    @Test
    void registeringIdenticalContentAgainIsANoOp() {
        RegisterWorkflowResponse first = register(Workflows.diamond("etl"), 201);
        RegisterWorkflowResponse again = register(Workflows.diamond("etl"), 200);

        assertThat(again.created()).isFalse();
        assertThat(again.version()).isEqualTo(1);
        assertThat(again.definitionId()).isEqualTo(first.definitionId());
    }

    @Test
    void changedContentBecomesTheNextVersionAndRetiresThePrevious() {
        register(Workflows.diamond("etl"), 201);
        RegisterWorkflowResponse v2 = register(
                Workflows.withSteps("etl", List.of(StepSpec.http("extract"), StepSpec.http("load", "extract"))), 201);

        assertThat(v2.version()).isEqualTo(2);
        WorkflowDefinitionView current = http.get().uri("/api/v1/workflows/etl").exchange()
                .expectStatus().isOk()
                .expectBody(WorkflowDefinitionView.class).returnResult().getResponseBody();
        assertThat(current.version()).isEqualTo(2);
        assertThat(current.steps()).extracting(StepSpec::stepKey).containsExactly("extract", "load");
        assertThat(jdbc.sql("SELECT version FROM workflow_definitions WHERE workflow_name = 'etl' AND is_active")
                .query(Integer.class).list()).containsExactly(2);
    }

    @Test
    void anImpossibleDagIsRejectedWith422ListingEveryProblem() {
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(Workflows.withSteps("broken", List.of(
                        StepSpec.http("A", "C"), StepSpec.http("B", "A"), StepSpec.http("C", "B"),
                        StepSpec.http("D", "nope"))))
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody()
                .jsonPath("$.problems.length()").isEqualTo(1)
                .jsonPath("$.problems[0]").isEqualTo("step 'D' depends on unknown step 'nope'");

        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(Workflows.withSteps("broken", List.of(
                        StepSpec.http("A", "C"), StepSpec.http("B", "A"), StepSpec.http("C", "B"))))
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody().jsonPath("$.problems[0]").isEqualTo("dependency cycle among steps: A, B, C");

        assertThat(jdbc.sql("SELECT count(*) FROM workflow_definitions").query(Integer.class).single()).isZero();
    }

    @Test
    void moreThanTwentyRetriesIsRejected() {
        RegisterWorkflowRequest tooMany = new RegisterWorkflowRequest("etl", "svc", "http://localhost:8081", null, null,
                21, List.of(new StepSpec("extract", null, null, null, 50, null)));
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON).body(tooMany)
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody()
                .jsonPath("$.problems[0]").isEqualTo("maxRetries 21 is more than the limit of 20")
                .jsonPath("$.problems[1]").isEqualTo("step 'extract': maxRetries 50 is more than the limit of 20");
    }

    @Test
    void unixStyleCronGetsAHint() {
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(Workflows.withCron("nightly", "0 2 * * *"))
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody().jsonPath("$.problems[0]").value(String.class,
                        p -> assertThat(p).contains("Did you mean '0 0 2 * * *'?"));
    }

    @Test
    void relativeEndpointsNeedACallbackBaseUrl() {
        RegisterWorkflowRequest noBase = new RegisterWorkflowRequest("etl", "svc", null, null, null, null,
                List.of(StepSpec.http("extract")));
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON).body(noBase)
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody().jsonPath("$.problems[0]")
                .isEqualTo("step 'extract': relative targetEndpoint '/chronopulse/execute' needs a callbackBaseUrl");
    }

    @Test
    void malformedFieldsAreRejectedWith400() {
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"workflowName": "Bad Name", "ownerService": "", "steps": [{"stepKey": "a b"}]}
                        """)
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.problems").value(List.class, problems -> assertThat(problems).anySatisfy(
                        p -> assertThat((String) p).startsWith("workflowName:")))
                .jsonPath("$.problems").value(List.class, problems -> assertThat(problems).anySatisfy(
                        p -> assertThat((String) p).startsWith("ownerService:")))
                .jsonPath("$.problems").value(List.class, problems -> assertThat(problems).anySatisfy(
                        p -> assertThat((String) p).startsWith("steps[0].stepKey:")));
    }

    @Test
    void nextRunIsComputedInTheWorkflowsTimezone() {
        RegisterWorkflowRequest base = Workflows.withCron("india-9am", "0 0 9 * * *");
        RegisterWorkflowRequest inKolkata = new RegisterWorkflowRequest(base.workflowName(), base.ownerService(),
                base.callbackBaseUrl(), base.cronExpression(), "Asia/Kolkata", null, base.steps());

        Instant next = register(inKolkata, 201).nextRunAt();

        assertThat(next.atZone(java.time.ZoneId.of("Asia/Kolkata")).getHour()).isEqualTo(9);
        assertThat(next).isCloseTo(Instant.now().plus(12, ChronoUnit.HOURS), within(12, ChronoUnit.HOURS));
    }

    private RegisterWorkflowResponse register(RegisterWorkflowRequest request, int expectedStatus) {
        return http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON).body(request)
                .exchange()
                .expectStatus().isEqualTo(expectedStatus)
                .expectBody(RegisterWorkflowResponse.class).returnResult().getResponseBody();
    }
}
