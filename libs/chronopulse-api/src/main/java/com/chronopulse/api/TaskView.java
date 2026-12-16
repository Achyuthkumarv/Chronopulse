package com.chronopulse.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One task of a run, as shown by {@code GET /api/v1/runs/{runId}}. */
public record TaskView(
        UUID id,
        String stepKey,
        String status,
        List<String> dependsOn,
        int attemptCount,
        int maxRetries,
        String workerId,
        Map<String, Object> input,
        Map<String, Object> output,
        String lastError,
        Instant scheduledAt,
        Instant startedAt,
        Instant finishedAt) {
}
