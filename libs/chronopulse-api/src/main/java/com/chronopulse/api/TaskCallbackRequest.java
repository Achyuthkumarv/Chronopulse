package com.chronopulse.api;

import java.util.Map;

/**
 * Body of {@code POST /api/v1/tasks/{taskId}/callback}: the result of a step that was dispatched
 * asynchronously (Kafka mode), reported by the service that ran it.
 *
 * @param fencingToken the token from the dispatch request; a stale token is rejected with 409
 */
public record TaskCallbackRequest(
        long fencingToken,
        boolean success,
        Map<String, Object> output,
        String errorMessage,
        String stackTrace) {

    public static TaskCallbackRequest succeeded(long fencingToken, Map<String, Object> output) {
        return new TaskCallbackRequest(fencingToken, true, output, null, null);
    }

    public static TaskCallbackRequest failed(long fencingToken, String errorMessage, String stackTrace) {
        return new TaskCallbackRequest(fencingToken, false, Map.of(), errorMessage, stackTrace);
    }
}
