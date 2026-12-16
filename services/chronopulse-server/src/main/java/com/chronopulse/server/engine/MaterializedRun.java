package com.chronopulse.server.engine;

import java.time.Instant;
import java.util.UUID;

/**
 * Result of materializing a run.
 *
 * @param created  false when the idempotency key matched an existing run, which is returned instead
 * @param startsAt when the run's first steps are due
 */
public record MaterializedRun(UUID runId, String workflowName, String status, boolean created, Instant startsAt) {
}
