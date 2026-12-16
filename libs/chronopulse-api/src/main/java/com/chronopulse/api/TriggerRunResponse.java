package com.chronopulse.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Result of a trigger.
 *
 * @param deduplicated true when the Idempotency-Key matched an earlier trigger and its run was returned
 * @param startsAt     when the run's first steps become due: now, or the requested {@code runAt}
 */
public record TriggerRunResponse(UUID runId, String workflowName, String status, boolean deduplicated,
                                 Instant startsAt) {

    public TriggerRunResponse(UUID runId, String workflowName, String status, boolean deduplicated) {
        this(runId, workflowName, status, deduplicated, null);
    }
}
