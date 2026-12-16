package com.chronopulse.server.dispatch;

/**
 * What came back from one dispatch attempt.
 *
 * @param outcome      how the attempt ended, or that it was handed off
 * @param outputJson   the step's output as JSON (SUCCEEDED only)
 * @param errorMessage why the attempt failed: the step's own message, or a transport problem
 * @param stackTrace   the step's or the transport's stack trace, if any
 * @param durationMs   wall time of the attempt, or of the hand-off for ACCEPTED
 */
public record DispatchResult(Outcome outcome, String outputJson, String errorMessage, String stackTrace,
                             long durationMs) {

    public enum Outcome {
        /** The step ran and succeeded. */
        SUCCEEDED,
        /** The step failed or could not be reached. */
        FAILED,
        /** Handed off asynchronously (Kafka); the owning service reports the result via the callback API. */
        ACCEPTED
    }

    public static DispatchResult succeeded(String outputJson, long durationMs) {
        return new DispatchResult(Outcome.SUCCEEDED, outputJson, null, null, durationMs);
    }

    public static DispatchResult failed(String errorMessage, String stackTrace, long durationMs) {
        return new DispatchResult(Outcome.FAILED, null, errorMessage, stackTrace, durationMs);
    }

    public static DispatchResult accepted(long durationMs) {
        return new DispatchResult(Outcome.ACCEPTED, null, null, null, durationMs);
    }

    public boolean success() {
        return outcome == Outcome.SUCCEEDED;
    }
}
