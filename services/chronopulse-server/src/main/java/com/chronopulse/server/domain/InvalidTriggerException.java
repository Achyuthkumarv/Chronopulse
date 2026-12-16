package com.chronopulse.server.domain;

/** A trigger request that cannot be carried out as asked, for example a start time too far ahead. */
public class InvalidTriggerException extends RuntimeException {

    public InvalidTriggerException(String message) {
        super(message);
    }
}
