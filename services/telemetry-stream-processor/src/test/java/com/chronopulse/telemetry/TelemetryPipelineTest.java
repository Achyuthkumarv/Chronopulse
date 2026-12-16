package com.chronopulse.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.api.AnomalyAlert;
import com.chronopulse.api.ChronoTopics;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.telemetry.api.MetricsController.StepMetrics;
import com.chronopulse.telemetry.config.TelemetryProperties;
import com.chronopulse.telemetry.store.TelemetryStore.LoggedEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/** Events in on the telemetry topic; metrics, deduplication and alerts out. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@Import(TestcontainersConfiguration.class)
class TelemetryPipelineTest {

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    KafkaContainer kafkaContainer;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper mapper;

    @Autowired
    RestTestClient http;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE execution_events, step_metrics_minute, anomaly_alerts").update();
    }

    @Test
    void aRedeliveredEventIsCountedOnce() {
        TelemetryEvent event = event("dedup-wf", TelemetryEventType.TASK_COMPLETED, Instant.now());

        send(event);
        send(event); // what at-least-once delivery does after a crash

        await().atMost(Duration.ofSeconds(20)).until(() -> processedCount() == 1);
        send(event("dedup-wf", TelemetryEventType.TASK_COMPLETED, Instant.now())); // a fresh one as a marker
        await().atMost(Duration.ofSeconds(20)).until(() -> processedCount() == 2);
        assertThat(attempts("dedup-wf")).isEqualTo(2);
    }

    @Test
    void fiveFailuresOfOneStepRaiseAnAlertOnTheTopicAndInTheDatabase() {
        Instant now = Instant.now();
        for (int i = 0; i < 5; i++) {
            send(event("alert-wf", TelemetryEventType.TASK_RETRY_SCHEDULED, now.plusMillis(i)));
        }

        await().atMost(Duration.ofSeconds(20)).until(() ->
                jdbc.sql("SELECT count(*) FROM anomaly_alerts WHERE workflow_name = 'alert-wf'").query(Integer.class).single() == 1);

        AnomalyAlert alert = readAlert("alert-wf:charge");
        assertThat(alert.type()).isEqualTo(AnomalyAlert.Type.FAILURE_RATE_BREACH);
        assertThat(alert.failures()).isEqualTo(5);
        assertThat(alert.sampleEvent().errorMessage()).isEqualTo("Connection refused: ledger-service:8080");
    }

    @Test
    void servesPerStepMetrics() {
        Instant now = Instant.now();
        send(event("metrics-wf", TelemetryEventType.TASK_COMPLETED, now));
        send(event("metrics-wf", TelemetryEventType.TASK_COMPLETED, now));
        send(event("metrics-wf", TelemetryEventType.TASK_RETRY_SCHEDULED, now));
        send(event("metrics-wf", TelemetryEventType.TASK_LEASED, now)); // not an attempt ending: not counted
        await().atMost(Duration.ofSeconds(20)).until(() -> processedCount() == 4);

        StepMetrics metrics = http.get().uri("/api/v1/metrics/metrics-wf/charge?minutes=5").exchange()
                .expectStatus().isOk()
                .expectBody(StepMetrics.class).returnResult().getResponseBody();

        assertThat(metrics.attempts()).isEqualTo(3);
        assertThat(metrics.failures()).isEqualTo(1);
        assertThat(metrics.failureRate()).isCloseTo(1 / 3.0, org.assertj.core.data.Offset.offset(0.001));
        assertThat(metrics.avgDurationMs()).isEqualTo(250);
    }

    @Test
    void servesTheExecutionLogOfARunInEventTimeOrder() {
        UUID runId = UUID.randomUUID();
        Instant t0 = Instant.now().minusSeconds(10);
        send(event("log-wf", TelemetryEventType.TASK_RETRY_SCHEDULED, t0.plusSeconds(2), runId));
        send(event("log-wf", TelemetryEventType.TASK_LEASED, t0, runId));
        send(event("log-wf", TelemetryEventType.TASK_COMPLETED, t0.plusSeconds(5), runId));
        send(event("log-wf", TelemetryEventType.TASK_COMPLETED, t0, UUID.randomUUID())); // another run
        await().atMost(Duration.ofSeconds(20)).until(() -> processedCount() == 4);

        LoggedEvent[] log = http.get().uri("/api/v1/runs/{id}/events", runId).exchange()
                .expectStatus().isOk()
                .expectBody(LoggedEvent[].class).returnResult().getResponseBody();

        assertThat(log).extracting(LoggedEvent::eventType)
                .containsExactly("TASK_LEASED", "TASK_RETRY_SCHEDULED", "TASK_COMPLETED");
        assertThat(log[1].errorMessage()).isEqualTo("Connection refused: ledger-service:8080");
        assertThat(log[2].durationMs()).isEqualTo(250L);
    }

    @Test
    void servesTheDetectorSettingsInForce() {
        TelemetryProperties.Detector detector = http.get().uri("/api/v1/detector").exchange()
                .expectStatus().isOk()
                .expectBody(TelemetryProperties.Detector.class).returnResult().getResponseBody();

        assertThat(detector.failureRateThreshold()).isEqualTo(0.5);
        assertThat(detector.windowSeconds()).isEqualTo(60);
        assertThat(detector.minSamples()).isEqualTo(5);
    }

    @Test
    void prometheusCanScrapeTheService() {
        String body = http.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("jvm_memory_used_bytes");
    }

    private void send(TelemetryEvent event) {
        kafka.send(ChronoTopics.TELEMETRY_EVENTS, event.workflowRunId().toString(), mapper.writeValueAsString(event)).join();
    }

    private int processedCount() {
        return jdbc.sql("SELECT count(*) FROM execution_events").query(Integer.class).single();
    }

    private int attempts(String workflow) {
        return jdbc.sql("SELECT COALESCE(SUM(attempts), 0) FROM step_metrics_minute WHERE workflow_name = :w")
                .param("w", workflow).query(Integer.class).single();
    }

    private AnomalyAlert readAlert(String key) {
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafkaContainer.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of(ChronoTopics.ANOMALY_ALERTS));
            List<String> values = new ArrayList<>();
            Instant deadline = Instant.now().plusSeconds(20);
            while (values.isEmpty() && Instant.now().isBefore(deadline)) {
                consumer.poll(Duration.ofMillis(250)).forEach(r -> {
                    if (key.equals(r.key())) {
                        values.add(r.value());
                    }
                });
            }
            assertThat(values).as("alert on the topic").isNotEmpty();
            return mapper.readValue(values.getFirst(), AnomalyAlert.class);
        }
    }

    private static TelemetryEvent event(String workflow, TelemetryEventType type, Instant at) {
        return event(workflow, type, at, UUID.randomUUID());
    }

    private static TelemetryEvent event(String workflow, TelemetryEventType type, Instant at, UUID runId) {
        boolean failure = type.failedAttempt();
        return new TelemetryEvent(UUID.randomUUID(), type, workflow, runId, UUID.randomUUID(), "charge", 1,
                type.endsAttempt() ? 250L : null, failure ? "Connection refused: ledger-service:8080" : null,
                failure ? "java.net.ConnectException: Connection refused" : null, "worker-1", "x", at);
    }
}
