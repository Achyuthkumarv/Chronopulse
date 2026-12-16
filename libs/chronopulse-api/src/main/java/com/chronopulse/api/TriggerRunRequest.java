package com.chronopulse.api;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Optional body of {@code POST /api/v1/workflows/{name}/trigger}.
 *
 * @param input input for the root steps
 * @param runAt when the run should start, e.g. {@code "2026-12-18T15:00:00+05:30"}; a past time means now
 * @param delay how long from now the run should start, as an ISO-8601 duration such as {@code "PT10M"};
 *              at most one of {@code runAt} and {@code delay} may be given
 */
public record TriggerRunRequest(Map<String, Object> input, Instant runAt, Duration delay) {

    public TriggerRunRequest {
        input = input == null ? Map.of() : input;
    }

    /** A run that starts now. */
    public TriggerRunRequest(Map<String, Object> input) {
        this(input, null, null);
    }
}
