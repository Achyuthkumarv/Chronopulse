package com.chronopulse.server.telemetry;

import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.domain.TaskExecution;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Builds telemetry events from engine state. */
public final class Events {

    private Events() {
    }

    public static TelemetryEvent run(TelemetryEventType type, UUID runId, String workflowName, String status,
                                     String errorMessage) {
        return new TelemetryEvent(UUID.randomUUID(), type, workflowName, runId, null, null, null, null,
                errorMessage, null, null, status, Instant.now());
    }

    public static TelemetryEvent task(TelemetryEventType type, String workflowName, TaskExecution task, String status,
                                      String errorMessage, String stackTrace) {
        return task(type, workflowName, task.workflowRunId(), task.id(), task.stepKey(), task.attemptCount(),
                task.startedAt(), task.workerId(), status, errorMessage, stackTrace);
    }

    public static TelemetryEvent task(TelemetryEventType type, String workflowName, UUID runId, UUID taskId,
                                      String stepKey, Integer attempt, Instant attemptStartedAt, String workerId,
                                      String status, String errorMessage, String stackTrace) {
        Long durationMs = type.endsAttempt() && attemptStartedAt != null
                ? Duration.between(attemptStartedAt, Instant.now()).toMillis()
                : null;
        return new TelemetryEvent(UUID.randomUUID(), type, workflowName, runId, taskId, stepKey, attempt, durationMs,
                errorMessage, stackTrace, workerId, status, Instant.now());
    }
}
