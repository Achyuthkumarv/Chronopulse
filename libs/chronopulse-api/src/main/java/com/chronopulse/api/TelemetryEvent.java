package com.chronopulse.api;

import java.time.Instant;
import java.util.UUID;

/**
 * One state transition, as published to {@link ChronoTopics#TELEMETRY_EVENTS} (spec 3.5). Fields that
 * do not apply to an event type are null: run events have no task, successes have no error.
 *
 * @param eventId    unique per event; consumers use it to drop the duplicates at-least-once delivery produces
 * @param attempt    which attempt of the task this is about (1-based)
 * @param durationMs how long the attempt ran, for attempt-ending events
 * @param status     the run's or task's status after the transition
 */
public record TelemetryEvent(
        UUID eventId,
        TelemetryEventType eventType,
        String workflowName,
        UUID workflowRunId,
        UUID taskId,
        String stepKey,
        Integer attempt,
        Long durationMs,
        String errorMessage,
        String stackTrace,
        String workerId,
        String status,
        Instant timestamp) {
}
