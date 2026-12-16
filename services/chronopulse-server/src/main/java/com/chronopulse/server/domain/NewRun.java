package com.chronopulse.server.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * The values needed to insert a run; it starts RUNNING with an empty shared context.
 *
 * @param startsAt when its first steps become due; null means now
 */
public record NewRun(UUID definitionId, String workflowName, String idempotencyKey, Instant startsAt) {

    /** A run that starts now. */
    public NewRun(UUID definitionId, String workflowName, String idempotencyKey) {
        this(definitionId, workflowName, idempotencyKey, null);
    }
}
