package com.chronopulse.server.domain;

import com.chronopulse.api.ExecutionMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One row of {@code task_executions}, exactly as stored.
 *
 * <p>JSON columns are kept as raw JSON text. The repository never parses them, which keeps it free of
 * any JSON library; services parse only the payloads they actually need.
 */
public record TaskExecution(
        UUID id,
        UUID workflowRunId,
        String stepKey,
        ExecutionMode executionMode,
        String targetEndpoint,
        List<String> dependsOn,
        String inputPayload,
        String outputPayload,
        TaskStatus status,
        int attemptCount,
        int maxRetries,
        int timeoutMs,
        Instant scheduledAt,
        String workerId,
        Instant leaseExpiresAt,
        long fencingToken,
        String lastError,
        String lastStackTrace,
        Instant startedAt,
        Instant finishedAt) {
}
