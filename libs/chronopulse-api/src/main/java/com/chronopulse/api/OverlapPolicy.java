package com.chronopulse.api;

/**
 * What a cron tick does while an earlier run of the same workflow is still going. Manual triggers
 * always run: they are an explicit request.
 */
public enum OverlapPolicy {
    /** Start another run anyway (the default). */
    ALLOW,
    /** Do nothing for this tick, and record a RUN_SKIPPED event. */
    SKIP
}
