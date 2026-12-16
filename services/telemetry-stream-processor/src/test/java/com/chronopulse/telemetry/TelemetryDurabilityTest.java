package com.chronopulse.telemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chronopulse.api.AnomalyAlert;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.telemetry.config.KafkaConfig;
import com.chronopulse.telemetry.config.TelemetryProperties;
import com.chronopulse.telemetry.consumer.EventProcessor;
import com.chronopulse.telemetry.detector.SlidingWindowAnomalyDetector;
import com.chronopulse.telemetry.detector.SlidingWindowAnomalyDetector.WindowCounts;
import com.chronopulse.telemetry.store.Housekeeping;
import com.chronopulse.telemetry.store.TelemetryStore;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The detector's memory survives a restart and a rollback, and old rows are deleted (plan/phase-11,
 * 11b and 11c). These tests call the store and the processor directly instead of going through Kafka,
 * so they control exactly what "restart" and "rollback" mean.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class TelemetryDurabilityTest {

    private static final TelemetryProperties.Detector SETTINGS = new TelemetryProperties.Detector(60, 5, 0.5, 60);

    @Autowired
    TelemetryStore store;

    @Autowired
    Housekeeping housekeeping;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JsonMapper mapper;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE execution_events, step_metrics_minute, anomaly_alerts").update();
    }

    @Test
    void aRestartRemembersTheFailuresOfTheLastWindow() {
        Instant now = Instant.now();
        for (int i = 0; i < 4; i++) {
            store.recordEvent(failure("restart-wf", now.minusSeconds(10 - i)));
        }
        store.recordEvent(failure("restart-wf", now.minusSeconds(600))); // long gone from the window

        SlidingWindowAnomalyDetector restarted = KafkaConfig.restoredDetector(SETTINGS, store, now);

        assertThat(restarted.counts("restart-wf", "charge")).isEqualTo(new WindowCounts(4, 4));
        assertThat(restarted.onEvent(failure("restart-wf", now)))
                .as("the 5th failure alerts, as it would have without the restart")
                .hasValueSatisfying(a -> assertThat(a.failures()).isEqualTo(5));
    }

    @Test
    void aRestartRemembersTheCooldownOfARecentAlert() {
        Instant now = Instant.now();
        SlidingWindowAnomalyDetector before = new SlidingWindowAnomalyDetector(SETTINGS);
        AnomalyAlert alert = null;
        for (int i = 0; i < 5; i++) {
            TelemetryEvent event = failure("cooldown-wf", now.minusSeconds(20 - i));
            store.recordEvent(event);
            alert = before.onEvent(event).orElse(alert);
        }
        assertThat(alert).isNotNull();
        store.saveAlert(alert, mapper.writeValueAsString(alert));

        SlidingWindowAnomalyDetector restarted = KafkaConfig.restoredDetector(SETTINGS, store, now);

        assertThat(restarted.onEvent(failure("cooldown-wf", now)))
                .as("still inside the 60 s cooldown of the alert raised before the restart").isEmpty();
    }

    @Test
    void aRolledBackEventIsTakenBackOutOfTheDetector() {
        SlidingWindowAnomalyDetector detector = new SlidingWindowAnomalyDetector(SETTINGS);
        @SuppressWarnings("unchecked")
        KafkaOperations<String, String> brokenKafka = mock(KafkaOperations.class);
        when(brokenKafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));
        EventProcessor processor = new EventProcessor(store, detector, brokenKafka, mapper);

        Instant now = Instant.now();
        for (int i = 0; i < 4; i++) {
            TelemetryEvent event = failure("rollback-wf", now.minusSeconds(10 - i));
            tx.execute(s -> processor.process(event));
        }
        TelemetryEvent fifth = failure("rollback-wf", now);
        assertThatThrownBy(() -> tx.execute(s -> processor.process(fifth)))
                .as("the alert cannot be published, so the transaction rolls back")
                .hasMessageContaining("Could not publish alert");

        assertThat(detector.counts("rollback-wf", "charge")).as("the 5th failure was taken back out")
                .isEqualTo(new WindowCounts(4, 4));
        assertThat(eventsLogged(fifth.eventId())).isZero();

        // Kafka redelivers the event once the broker is back: it is counted once and alerts.
        @SuppressWarnings("unchecked")
        KafkaOperations<String, String> kafka = mock(KafkaOperations.class);
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
        EventProcessor recovered = new EventProcessor(store, detector, kafka, mapper);
        Optional<AnomalyAlert> alert = tx.execute(s -> recovered.process(fifth));

        assertThat(alert).hasValueSatisfying(a -> {
            assertThat(a.attempts()).isEqualTo(5);
            assertThat(a.failures()).isEqualTo(5);
        });
    }

    @Test
    void housekeepingDeletesRowsPastTheirRetention() {
        Instant now = Instant.now();
        store.recordEvent(failure("old-wf", now.minus(Duration.ofDays(8))));
        store.recordEvent(failure("old-wf", now.minus(Duration.ofDays(6))));
        TelemetryEvent old = failure("old-wf", now.minus(Duration.ofDays(31)));
        store.recordAttempt(old);
        store.recordAttempt(failure("old-wf", now));
        SlidingWindowAnomalyDetector detector = new SlidingWindowAnomalyDetector(SETTINGS);
        for (int i = 0; i < 4; i++) {
            detector.onEvent(failure("old-wf", now));
        }
        AnomalyAlert alert = detector.onEvent(failure("old-wf", now)).orElseThrow();
        store.saveAlert(alert, mapper.writeValueAsString(alert));
        jdbc.sql("UPDATE anomaly_alerts SET created_at = :at")
                .param("at", now.minus(Duration.ofDays(31)).atOffset(ZoneOffset.UTC)).update();

        housekeeping.deleteExpired();

        assertThat(count("execution_events")).as("8-day-old event gone, 6-day-old kept").isEqualTo(1);
        assertThat(count("step_metrics_minute")).as("31-day-old minute gone").isEqualTo(1);
        assertThat(count("anomaly_alerts")).isZero();
    }

    private int eventsLogged(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM execution_events WHERE event_id = :id").param("id", eventId)
                .query(Integer.class).single();
    }

    private int count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }

    private static TelemetryEvent failure(String workflow, Instant at) {
        return new TelemetryEvent(UUID.randomUUID(), TelemetryEventType.TASK_RETRY_SCHEDULED, workflow,
                UUID.randomUUID(), UUID.randomUUID(), "charge", 1, 250L, "boom", null, "worker-1", "RETRY_WAIT", at);
    }
}
