package com.chronopulse.server.telemetry;

import static com.chronopulse.api.TelemetryEventType.RUN_COMPLETED;
import static com.chronopulse.api.TelemetryEventType.RUN_FAILED;
import static com.chronopulse.api.TelemetryEventType.RUN_STARTED;
import static com.chronopulse.api.TelemetryEventType.TASK_COMPLETED;
import static com.chronopulse.api.TelemetryEventType.TASK_DEAD_LETTER;
import static com.chronopulse.api.TelemetryEventType.TASK_LEASED;
import static com.chronopulse.api.TelemetryEventType.TASK_SKIPPED;
import static com.chronopulse.api.TelemetryEventType.TASK_UNBLOCKED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.api.ChronoTopics;
import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.api.TriggerRunResponse;
import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.engine.WorkerPoller;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.TopicReader;
import com.chronopulse.server.support.Workflows;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/** A whole run, observed only through the event stream. */
class OutboxEndToEndTest extends IntegrationTest {

    @Autowired
    WorkerPoller poller;

    @Autowired
    OutboxPublisher publisher;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JsonMapper mapper;

    @Test
    void everyTransitionOfARunReachesTheTopicInCausalOrder() {
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(Workflows.diamond("etl")).exchange().expectStatus().isCreated();
        UUID runId = http.post().uri("/api/v1/workflows/etl/trigger").exchange().expectStatus().isAccepted()
                .expectBody(TriggerRunResponse.class).returnResult().getResponseBody().runId();
        fakeDispatcher.respondWith(request -> DispatchResult.succeeded("{}", 1));
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            poller.poll();
            return fixtures.run(runId).status() == RunStatus.COMPLETED;
        });

        publisher.publishBatch();

        try (TopicReader reader = new TopicReader(kafka.getBootstrapServers(), ChronoTopics.TELEMETRY_EVENTS)) {
            List<TelemetryEvent> events = reader.readKeyUntil(runId.toString(),
                            records -> records.stream().anyMatch(r -> r.value().contains("RUN_COMPLETED")),
                            Duration.ofSeconds(20))
                    .stream().map(r -> mapper.readValue(r.value(), TelemetryEvent.class)).toList();

            List<TelemetryEventType> types = events.stream().map(TelemetryEvent::eventType).toList();
            assertThat(types.getFirst()).isEqualTo(RUN_STARTED);
            assertThat(types.getLast()).isEqualTo(RUN_COMPLETED);
            assertThat(types).filteredOn(t -> t == TASK_LEASED).hasSize(4);
            assertThat(types).filteredOn(t -> t == TASK_COMPLETED).hasSize(4);
            assertThat(indexOf(events, TASK_COMPLETED, "extract"))
                    .as("extract completes before its dependents are even leased")
                    .isLessThan(indexOf(events, TASK_LEASED, "left"))
                    .isLessThan(indexOf(events, TASK_LEASED, "right"));
            assertThat(indexOf(events, TASK_COMPLETED, "left")).isLessThan(indexOf(events, TASK_LEASED, "join"));
            assertThat(events).filteredOn(e -> e.eventType() == TASK_UNBLOCKED).extracting(TelemetryEvent::stepKey)
                    .as("one TASK_UNBLOCKED per step that waited on others").containsExactlyInAnyOrder("left", "right", "join");
            assertThat(indexOf(events, TASK_UNBLOCKED, "join"))
                    .as("join becomes runnable only after both of its dependencies completed")
                    .isGreaterThan(indexOf(events, TASK_COMPLETED, "left"))
                    .isGreaterThan(indexOf(events, TASK_COMPLETED, "right"))
                    .isLessThan(indexOf(events, TASK_LEASED, "join"));
            assertThat(events).filteredOn(e -> e.eventType() == TASK_COMPLETED)
                    .allSatisfy(e -> {
                        assertThat(e.workflowName()).isEqualTo("etl");
                        assertThat(e.attempt()).isEqualTo(1);
                        assertThat(e.durationMs()).isNotNull().isGreaterThanOrEqualTo(0);
                    });
            assertThat(events).extracting(TelemetryEvent::eventId).doesNotHaveDuplicates();
        }
    }

    @Test
    void aDeadLetteredRunReportsItsFailureInOrder() {
        RegisterWorkflowRequest d = Workflows.diamond("etl");
        http.post().uri("/api/v1/workflows/register").contentType(MediaType.APPLICATION_JSON)
                .body(new RegisterWorkflowRequest(d.workflowName(), d.ownerService(), d.callbackBaseUrl(), null, null,
                        0, d.steps()))
                .exchange().expectStatus().isCreated();
        UUID runId = http.post().uri("/api/v1/workflows/etl/trigger").exchange().expectStatus().isAccepted()
                .expectBody(TriggerRunResponse.class).returnResult().getResponseBody().runId();
        fakeDispatcher.respondWith(request -> DispatchResult.failed("source is down", null, 1));
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            poller.poll();
            return fixtures.run(runId).status() == RunStatus.FAILED;
        });

        publisher.publishBatch();

        try (TopicReader reader = new TopicReader(kafka.getBootstrapServers(), ChronoTopics.TELEMETRY_EVENTS)) {
            List<TelemetryEvent> events = reader.readKeyUntil(runId.toString(),
                            records -> records.stream().anyMatch(r -> r.value().contains("RUN_FAILED")),
                            Duration.ofSeconds(20))
                    .stream().map(r -> mapper.readValue(r.value(), TelemetryEvent.class)).toList();

            assertThat(events).extracting(TelemetryEvent::eventType)
                    .containsExactly(RUN_STARTED, TASK_LEASED, TASK_DEAD_LETTER, TASK_SKIPPED, TASK_SKIPPED,
                            TASK_SKIPPED, RUN_FAILED);
            assertThat(events.get(2).errorMessage()).isEqualTo("source is down");
            assertThat(events.subList(3, 6)).extracting(TelemetryEvent::stepKey)
                    .containsExactlyInAnyOrder("left", "right", "join");
        }
    }

    private static int indexOf(List<TelemetryEvent> events, TelemetryEventType type, String stepKey) {
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i).eventType() == type && stepKey.equals(events.get(i).stepKey())) {
                return i;
            }
        }
        throw new AssertionError("no " + type + " for " + stepKey);
    }
}
