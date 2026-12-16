package com.chronopulse.server.domain;

import java.util.UUID;

/**
 * A result arrived for a lease that is no longer current: the task was reclaimed and re-leased
 * (so its fencing token moved on), or it already left the LEASED state. The result must be
 * discarded. This is the zombie-worker protection described in spec section 2.3.
 */
public class StaleFencingTokenException extends RuntimeException {

    private final UUID taskId;
    private final long fencingToken;

    public StaleFencingTokenException(UUID taskId, long fencingToken) {
        super("Stale result for task " + taskId + ": fencing token " + fencingToken
                + " is no longer the current lease");
        this.taskId = taskId;
        this.fencingToken = fencingToken;
    }

    public UUID taskId() {
        return taskId;
    }

    public long fencingToken() {
        return fencingToken;
    }
}
