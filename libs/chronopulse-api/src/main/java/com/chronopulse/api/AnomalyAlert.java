package com.chronopulse.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Raised by the telemetry stream processor, published to {@link ChronoTopics#ANOMALY_ALERTS}.
 *
 * @param windowSeconds the sliding window the counts cover
 * @param sampleEvent   the event that tipped the window over, with its error and stack trace
 */
public record AnomalyAlert(
        UUID alertId,
        Type type,
        String workflowName,
        String stepKey,
        int windowSeconds,
        int attempts,
        int failures,
        double failureRate,
        TelemetryEvent sampleEvent,
        Instant timestamp) {

    public enum Type {
        /** Too many attempts of one step failed within the window. */
        FAILURE_RATE_BREACH,
        /** A task exhausted its retries. */
        DEAD_LETTER
    }
}
