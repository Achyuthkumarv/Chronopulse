package com.chronopulse.telemetry;

import static com.chronopulse.api.TelemetryEventType.TASK_COMPLETED;
import static com.chronopulse.api.TelemetryEventType.TASK_DEAD_LETTER;
import static com.chronopulse.api.TelemetryEventType.TASK_LEASED;
import static com.chronopulse.api.TelemetryEventType.TASK_RETRY_SCHEDULED;
import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.AnomalyAlert;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.telemetry.config.TelemetryProperties;
import com.chronopulse.telemetry.detector.SlidingWindowAnomalyDetector;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SlidingWindowAnomalyDetectorTest {

    private static final Instant T0 = Instant.parse("2026-11-23T12:00:00Z");

    private final SlidingWindowAnomalyDetector detector =
            new SlidingWindowAnomalyDetector(new TelemetryProperties.Detector(60, 5, 0.5, 60));

    @Test
    void needsEnoughSamplesBeforeJudgingTheRate() {
        for (int i = 0; i < 4; i++) {
            assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, i))).as("4 of 4 failed, but only 4 samples").isEmpty();
        }
        Optional<AnomalyAlert> alert = detector.onEvent(event(TASK_RETRY_SCHEDULED, 4));

        assertThat(alert).hasValueSatisfying(a -> {
            assertThat(a.type()).isEqualTo(AnomalyAlert.Type.FAILURE_RATE_BREACH);
            assertThat(a.attempts()).isEqualTo(5);
            assertThat(a.failures()).isEqualTo(5);
            assertThat(a.failureRate()).isEqualTo(1.0);
            assertThat(a.sampleEvent().stepKey()).isEqualTo("charge");
        });
    }

    @Test
    void staysQuietDuringTheCooldown() {
        for (int i = 0; i < 5; i++) {
            detector.onEvent(event(TASK_RETRY_SCHEDULED, i)); // alert at t=4
        }
        assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, 15))).as("still cooling down").isEmpty();

        // From t=64 the cooldown is over, but the window (60 s) must hold 5 samples again before judging.
        assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, 64))).as("window (4, 64]: 2 samples").isEmpty();
        assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, 65))).isEmpty();
        assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, 66))).isEmpty();
        assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, 67))).as("window (7, 67]: 5 of 5 failed").isPresent();
    }

    @Test
    void aHealthyMajorityKeepsTheRateBelowTheThreshold() {
        for (int i = 0; i < 6; i++) {
            detector.onEvent(event(TASK_COMPLETED, i));
        }
        for (int i = 6; i < 11; i++) {
            assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, i))).isEmpty(); // at most 5 of 11
        }
    }

    @Test
    void oldBucketsSlideOutOfTheWindow() {
        for (int i = 0; i < 4; i++) {
            detector.onEvent(event(TASK_RETRY_SCHEDULED, i));
        }
        // 2 minutes later the first four have left the window: this is 1 failure of 1 attempt.
        assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, 120))).isEmpty();
    }

    @Test
    void lateEventsCountAtTheirOwnTimeNotTheirArrivalTime() {
        detector.onEvent(event(TASK_COMPLETED, 200));
        // A burst of failures from five minutes earlier arrives late (say, an outbox drained):
        for (int i = 0; i < 5; i++) {
            assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, i))).isEmpty();
        }
    }

    @Test
    void everyDeadLetterAlertsImmediately() {
        assertThat(detector.onEvent(event(TASK_DEAD_LETTER, 0)))
                .hasValueSatisfying(a -> assertThat(a.type()).isEqualTo(AnomalyAlert.Type.DEAD_LETTER));
        assertThat(detector.onEvent(event(TASK_DEAD_LETTER, 1))).as("no cooldown for dead letters").isPresent();
    }

    @Test
    void ignoresEventsThatDoNotEndAnAttempt() {
        for (int i = 0; i < 10; i++) {
            assertThat(detector.onEvent(event(TASK_LEASED, i))).isEmpty();
        }
    }

    @Test
    void undoTakesAnEventBackOut() {
        for (int i = 0; i < 4; i++) {
            detector.onEvent(event(TASK_RETRY_SCHEDULED, i));
        }
        TelemetryEvent fifth = event(TASK_RETRY_SCHEDULED, 4);
        assertThat(detector.onEvent(fifth)).isPresent();

        detector.undo(fifth); // its transaction rolled back

        assertThat(detector.counts("billing", "charge")).isEqualTo(new SlidingWindowAnomalyDetector.WindowCounts(4, 4));
        assertThat(detector.onEvent(fifth)).as("the redelivery may alert again: the first alert never committed")
                .hasValueSatisfying(a -> assertThat(a.attempts()).isEqualTo(5));
    }

    @Test
    void undoKeepsTheCooldownOfAnEarlierCommittedAlert() {
        for (int i = 0; i < 5; i++) {
            detector.onEvent(event(TASK_RETRY_SCHEDULED, i)); // alert at t=4, committed
        }
        TelemetryEvent later = event(TASK_RETRY_SCHEDULED, 10);
        assertThat(detector.onEvent(later)).isEmpty();

        detector.undo(later);

        assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, 11))).as("still cooling down from t=4").isEmpty();
    }

    @Test
    void warmUpCountsWithoutAlerting() {
        java.util.List<TelemetryEvent> replay = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            replay.add(event(TASK_RETRY_SCHEDULED, i));
        }

        detector.warmUp(replay, java.util.Map.of("billing:charge", T0.plusSeconds(5)));

        assertThat(detector.counts("billing", "charge")).isEqualTo(new SlidingWindowAnomalyDetector.WindowCounts(6, 6));
        assertThat(detector.onEvent(event(TASK_RETRY_SCHEDULED, 6))).as("cooldown restored from the stored alert").isEmpty();

        SlidingWindowAnomalyDetector withoutAlerts =
                new SlidingWindowAnomalyDetector(new TelemetryProperties.Detector(60, 5, 0.5, 60));
        withoutAlerts.warmUp(replay, java.util.Map.of());
        assertThat(withoutAlerts.onEvent(event(TASK_RETRY_SCHEDULED, 6))).as("no stored alert: no cooldown").isPresent();
    }

    private static TelemetryEvent event(TelemetryEventType type, int secondsAfterT0) {
        return new TelemetryEvent(UUID.randomUUID(), type, "billing", UUID.randomUUID(), UUID.randomUUID(), "charge",
                1, 10L, type == TASK_COMPLETED ? null : "boom", null, "w", "x", T0.plusSeconds(secondsAfterT0));
    }
}
