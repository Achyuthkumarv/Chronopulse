package com.chronopulse.starter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.ChronoHeaders;
import com.chronopulse.api.HmacSignature;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.api.TaskDispatchResponse;
import com.chronopulse.starter.testapp.OrderSteps;
import com.chronopulse.starter.testapp.TestApplication;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes = TestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.application.name=starter-test-app",
        "chronopulse.client.server-url=http://localhost:1",
        "chronopulse.client.callback-base-url=http://localhost:2",
        "chronopulse.client.hmac-secret=test-secret",
        "chronopulse.client.register-on-startup=false"})
@AutoConfigureRestTestClient
class ChronoExecutionEndpointTest {

    @Autowired
    RestTestClient http;

    @Autowired
    JsonMapper mapper;

    @Autowired
    OrderSteps steps;

    @Test
    void runsTheMatchingStepWithAPopulatedContext() {
        TaskDispatchRequest request = request("orders", "reserve", Map.of("items", 4), Map.of());

        TaskDispatchResponse response = send(request, 200);

        assertThat(response.success()).isTrue();
        assertThat(response.output()).containsEntry("reserved", 4);
        TaskContext seen = steps.seen.getLast();
        assertThat(seen.taskId()).isEqualTo(request.taskId());
        assertThat(seen.workflowRunId()).isEqualTo(request.workflowRunId());
        assertThat(seen.fencingToken()).isEqualTo(7);
    }

    @Test
    void readsUpstreamOutputsAndConvertsReturnedObjects() {
        TaskDispatchResponse response = send(request("orders", "charge", Map.of(), Map.of("reserve", Map.of("reserved", 3))), 200);

        assertThat(response.output()).containsEntry("chargeId", "ch-1").containsEntry("amount", 30);
    }

    @Test
    void voidStepsReturnAnEmptyOutput() {
        assertThat(send(request("orders", "notify", Map.of(), Map.of()), 200).output()).isEmpty();
    }

    @Test
    void aThrowingStepReportsFailureWith200() {
        TaskDispatchResponse response = send(request("chaos", "explode", Map.of(), Map.of()), 200);

        assertThat(response.success()).isFalse();
        assertThat(response.errorMessage()).isEqualTo("kaboom");
        assertThat(response.stackTrace()).contains("IllegalStateException").contains("OrderSteps.explode");
    }

    @Test
    void unknownStepsAre404() {
        assertThat(send(request("orders", "refund", Map.of(), Map.of()), 404).errorMessage())
                .isEqualTo("No @ChronoTask for workflow 'orders' step 'refund'");
    }

    @Test
    void unsignedDispatchesAre401() {
        http.post().uri("/chronopulse/execute").contentType(MediaType.APPLICATION_JSON)
                .body(mapper.writeValueAsBytes(request("orders", "reserve", Map.of(), Map.of())))
                .exchange().expectStatus().isUnauthorized();
    }

    private TaskDispatchResponse send(TaskDispatchRequest request, int expectedStatus) {
        byte[] body = mapper.writeValueAsBytes(request);
        long ts = Instant.now().getEpochSecond();
        return http.post().uri("/chronopulse/execute").contentType(MediaType.APPLICATION_JSON)
                .header(ChronoHeaders.TIMESTAMP, Long.toString(ts))
                .header(ChronoHeaders.SIGNATURE, HmacSignature.sign("test-secret", ts, body))
                .body(body)
                .exchange()
                .expectStatus().isEqualTo(expectedStatus)
                .expectBody(TaskDispatchResponse.class).returnResult().getResponseBody();
    }

    private static TaskDispatchRequest request(String workflow, String step, Map<String, Object> input,
                                               Map<String, Object> context) {
        return new TaskDispatchRequest(UUID.randomUUID(), UUID.randomUUID(), workflow, step, 7, input, context);
    }
}
