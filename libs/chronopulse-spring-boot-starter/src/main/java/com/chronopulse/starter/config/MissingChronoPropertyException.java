package com.chronopulse.starter.config;

import java.util.List;

/** Thrown at startup when required {@code chronopulse.client.*} properties are not set. */
public class MissingChronoPropertyException extends RuntimeException {

    private final List<String> missing;

    public MissingChronoPropertyException(List<String> missing) {
        super("Missing required ChronoPulse client properties: " + String.join(", ", missing));
        this.missing = List.copyOf(missing);
    }

    public List<String> missing() {
        return missing;
    }
}
