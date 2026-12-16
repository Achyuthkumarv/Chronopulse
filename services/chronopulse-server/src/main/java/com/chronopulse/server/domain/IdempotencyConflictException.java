package com.chronopulse.server.domain;

/** An Idempotency-Key was reused for a different workflow than the one it was first used with. */
public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException(String key, String firstUsedFor) {
        super("Idempotency-Key '" + key + "' was already used to trigger workflow '" + firstUsedFor + "'");
    }
}
