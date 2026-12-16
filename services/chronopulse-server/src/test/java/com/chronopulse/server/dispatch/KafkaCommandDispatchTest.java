package com.chronopulse.server.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.TaskCallbackRequest;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.engine.TaskRunner;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.TopicReader;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/** The asynchronous round trip: command on a topic, lease kept, result via the callback API. */
class KafkaCommandDispatchTest extends IntegrationTest {

    private static final String TOPIC = "billing.commands";

    @Autowired
    TaskRunner runner;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JsonMapper mapper;

    @Test
    void aKafkaStepIsPublishedStaysLeasedAndCompletesOnCallback() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        jdbc.sql("UPDATE task_executions SET execution_mode = 'KAFKA_COMMAND', target_endpoint = :topic")
                .param("topic", TOPIC).update();
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        assertThat(leased.executionMode()).isEqualTo(ExecutionMode.KAFKA_COMMAND);

        runner.run(leased);

        assertThat(fixtures.statusOf(runId, "step-01")).as("handed off, not finished").isEqualTo(TaskStatus.LEASED);
        try (TopicReader reader = new TopicReader(kafka.getBootstrapServers(), TOPIC)) {
            TaskDispatchRequest command = mapper.readValue(
                    reader.readKeyUntil(runId.toString(), r -> !r.isEmpty(), Duration.ofSeconds(20)).getFirst().value(),
                    TaskDispatchRequest.class);
            assertThat(command.taskId()).isEqualTo(leased.id());
            assertThat(command.fencingToken()).isEqualTo(leased.fencingToken());

            // The owning service finishes and reports back.
            http.post().uri("/api/v1/tasks/" + command.taskId() + "/callback").contentType(MediaType.APPLICATION_JSON)
                    .body(TaskCallbackRequest.succeeded(command.fencingToken(), Map.of("pdf", "invoice-42.pdf")))
                    .exchange().expectStatus().isOk();
        }

        assertThat(fixtures.statusOf(runId, "step-01")).isEqualTo(TaskStatus.COMPLETED);
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.COMPLETED);
    }
}
