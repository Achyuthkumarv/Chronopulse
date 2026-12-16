package com.chronopulse.server.domain;

import com.chronopulse.api.ExecutionMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The values needed to insert a task. Everything else (id, attempt count, fencing token,
 * timestamps) starts at the column defaults in {@code V1__core_schema.sql}. {@code scheduledAt} is when
 * a PENDING task becomes due; null means now. A delayed run sets it on its root tasks.
 */
public record NewTask(
        UUID workflowRunId,
        String stepKey,
        ExecutionMode executionMode,
        String targetEndpoint,
        List<String> dependsOn,
        String inputPayload,
        TaskStatus status,
        int maxRetries,
        int timeoutMs,
        Instant scheduledAt) {

    public NewTask {
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        inputPayload = inputPayload == null ? "{}" : inputPayload;
    }

    /** A task that is due now (if PENDING). */
    public NewTask(UUID workflowRunId, String stepKey, ExecutionMode executionMode, String targetEndpoint,
                   List<String> dependsOn, String inputPayload, TaskStatus status, int maxRetries, int timeoutMs) {
        this(workflowRunId, stepKey, executionMode, targetEndpoint, dependsOn, inputPayload, status, maxRetries,
                timeoutMs, null);
    }
}
