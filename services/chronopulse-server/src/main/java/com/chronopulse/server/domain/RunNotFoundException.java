package com.chronopulse.server.domain;

import java.util.UUID;

/** No run with the given id exists. */
public class RunNotFoundException extends RuntimeException {

    public RunNotFoundException(UUID runId) {
        super("Run " + runId + " does not exist");
    }
}
