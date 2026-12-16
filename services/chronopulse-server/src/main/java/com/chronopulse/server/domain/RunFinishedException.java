package com.chronopulse.server.domain;

import java.util.UUID;

/** The run has already finished, so it cannot be cancelled. */
public class RunFinishedException extends RuntimeException {

    public RunFinishedException(UUID runId, RunStatus status) {
        super("Run " + runId + " has already finished as " + status);
    }
}
