package com.chronopulse.api;

import java.util.Map;

/**
 * What the owning service returns after executing a task (spec section 3.4).
 *
 * <p>{@code success = false} means the step ran and failed. Failing to run at all (timeouts,
 * connection errors, non-2xx responses) is detected by the dispatcher instead.
 *
 * @param success      whether the step completed
 * @param output       the step's result, merged into the run's shared context under the step key
 * @param errorMessage short failure reason when {@code success} is false
 * @param stackTrace   full stack trace when available; feeds the root-cause analysis later
 */
public record TaskDispatchResponse(
        boolean success,
        Map<String, Object> output,
        String errorMessage,
        String stackTrace) {

    public static TaskDispatchResponse ok(Map<String, Object> output) {
        return new TaskDispatchResponse(true, output == null ? Map.of() : output, null, null);
    }

    public static TaskDispatchResponse failed(String errorMessage, String stackTrace) {
        return new TaskDispatchResponse(false, Map.of(), errorMessage, stackTrace);
    }
}
