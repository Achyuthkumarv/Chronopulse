package com.chronopulse.server.domain;

import java.time.Instant;
import java.util.UUID;

/** One row of {@code workflow_runs}. {@code sharedContext} is raw JSON text. */
public record WorkflowRun(
        UUID id,
        UUID definitionId,
        String workflowName,
        String idempotencyKey,
        RunStatus status,
        String failureReason,
        String sharedContext,
        Instant startedAt,
        Instant finishedAt) {
}
