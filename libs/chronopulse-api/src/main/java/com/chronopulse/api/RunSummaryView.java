package com.chronopulse.api;

import java.time.Instant;
import java.util.UUID;

/** One line of {@code GET /api/v1/workflows/{name}/runs}. */
public record RunSummaryView(
        UUID id,
        String workflowName,
        String status,
        String idempotencyKey,
        Instant startedAt,
        Instant finishedAt) {
}
