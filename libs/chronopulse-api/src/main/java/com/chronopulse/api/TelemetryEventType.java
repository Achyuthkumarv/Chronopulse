package com.chronopulse.api;

/**
 * Kinds of telemetry events. Every attempt of a task ends with exactly one of TASK_COMPLETED,
 * TASK_RETRY_SCHEDULED, LEASE_EXPIRED or TASK_DEAD_LETTER, which is what makes failure rates
 * computable from the stream alone.
 *
 * <p>The other types record state changes that are not attempts: a task becoming runnable
 * (TASK_UNBLOCKED), being skipped or cancelled, and the run's own start and end. A cron tick that
 * was skipped because the previous run was still going is RUN_SKIPPED; it has no run of its own, so
 * its {@code workflowRunId} is the run that was still going.
 */
public enum TelemetryEventType {
    RUN_STARTED,
    TASK_UNBLOCKED,
    TASK_LEASED,
    TASK_COMPLETED,
    TASK_RETRY_SCHEDULED,
    TASK_DEAD_LETTER,
    TASK_SKIPPED,
    LEASE_EXPIRED,
    TASK_CANCELLED,
    RUN_COMPLETED,
    RUN_FAILED,
    RUN_CANCELLED,
    RUN_SKIPPED;

    /** True for the events that end one attempt of a task. */
    public boolean endsAttempt() {
        return this == TASK_COMPLETED || this == TASK_RETRY_SCHEDULED || this == LEASE_EXPIRED || this == TASK_DEAD_LETTER;
    }

    /** True for attempt endings that were not a success. */
    public boolean failedAttempt() {
        return endsAttempt() && this != TASK_COMPLETED;
    }
}
