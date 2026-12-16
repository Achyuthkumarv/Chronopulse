package com.chronopulse.server.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.TaskCallbackRequest;
import com.chronopulse.api.TaskCallbackResponse;
import com.chronopulse.api.TaskHeartbeatRequest;
import com.chronopulse.api.TaskHeartbeatResponse;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class TaskCallbackApiTest extends IntegrationTest {

    @Test
    void aHeartbeatWithTheCurrentTokenExtendsTheLease() {
        fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        jdbc.sql("UPDATE task_executions SET lease_expires_at = NOW() + INTERVAL '2 seconds'").update();

        TaskHeartbeatResponse response = http.post().uri("/api/v1/tasks/" + leased.id() + "/heartbeat")
                .contentType(MediaType.APPLICATION_JSON).body(new TaskHeartbeatRequest(leased.fencingToken()))
                .exchange().expectStatus().isOk()
                .expectBody(TaskHeartbeatResponse.class).returnResult().getResponseBody();

        assertThat(response.leaseExpiresAt()).isAfter(Instant.now().plusSeconds(25));
    }

    @Test
    void aHeartbeatWithAStaleTokenIs409AndAnUnknownTaskIs404() {
        fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();

        http.post().uri("/api/v1/tasks/" + leased.id() + "/heartbeat").contentType(MediaType.APPLICATION_JSON)
                .body(new TaskHeartbeatRequest(leased.fencingToken() + 1)).exchange().expectStatus().isEqualTo(409);
        http.post().uri("/api/v1/tasks/" + UUID.randomUUID() + "/heartbeat").contentType(MediaType.APPLICATION_JSON)
                .body(new TaskHeartbeatRequest(1)).exchange().expectStatus().isNotFound();
    }

    @Test
    void aSuccessCallbackCompletesTheTaskAndFinishesTheRun() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();

        TaskCallbackResponse response = callback(leased.id(),
                TaskCallbackRequest.succeeded(leased.fencingToken(), Map.of("rows", 9)), 200);

        assertThat(response.outcome()).isEqualTo("COMPLETED");
        assertThat(fixtures.statusOf(runId, "step-01")).isEqualTo(TaskStatus.COMPLETED);
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    void aFailureCallbackSchedulesARetry() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();

        TaskCallbackResponse response = callback(leased.id(),
                TaskCallbackRequest.failed(leased.fencingToken(), "consumer crashed", "trace"), 200);

        assertThat(response.outcome()).isEqualTo("RETRY_SCHEDULED");
        assertThat(fixtures.task(runId, "step-01").lastError()).isEqualTo("consumer crashed");
    }

    @Test
    void aCallbackWithAStaleTokenIs409() {
        fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();

        callback(leased.id(), TaskCallbackRequest.succeeded(leased.fencingToken() - 1, Map.of()), 409);
    }

    private TaskCallbackResponse callback(UUID taskId, TaskCallbackRequest request, int expectedStatus) {
        return http.post().uri("/api/v1/tasks/" + taskId + "/callback").contentType(MediaType.APPLICATION_JSON)
                .body(request).exchange()
                .expectStatus().isEqualTo(expectedStatus)
                .expectBody(TaskCallbackResponse.class).returnResult().getResponseBody();
    }
}
