package com.chronopulse.server.dag;

/** What happened to a task after a failed attempt. */
public enum FailureOutcome {
    /** Back to PENDING after a backoff. */
    RETRY_SCHEDULED,
    /** Retries exhausted; the task is DEAD_LETTER and its run is being wound down. */
    DEAD_LETTERED
}
