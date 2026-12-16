package com.chronopulse.server.domain;

/**
 * Lifecycle of one task.
 *
 * <pre>
 * BLOCKED --(all dependencies COMPLETED)--> PENDING --(leased by a worker)--> LEASED
 * LEASED  --(success)--> COMPLETED
 * LEASED  --(failure or lease expiry, retries left)--> PENDING, after a backoff
 * LEASED  --(failure or lease expiry, retries exhausted)--> DEAD_LETTER
 * BLOCKED --(an upstream task is DEAD_LETTER or SKIPPED)--> SKIPPED
 * BLOCKED, PENDING or LEASED --(the run is cancelled)--> CANCELLED
 * </pre>
 */
public enum TaskStatus {
    BLOCKED,
    PENDING,
    LEASED,
    COMPLETED,
    DEAD_LETTER,
    SKIPPED,
    CANCELLED
}
