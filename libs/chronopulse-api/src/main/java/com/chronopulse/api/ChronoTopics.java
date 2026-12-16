package com.chronopulse.api;

/** Kafka topics shared between services. */
public final class ChronoTopics {

    /** Every state transition of runs and tasks, keyed by run id so one run's events stay in order. */
    public static final String TELEMETRY_EVENTS = "job.telemetry.events";

    /** Alerts raised by the telemetry stream processor, keyed by {@code workflow:step}. */
    public static final String ANOMALY_ALERTS = "job.anomaly.alerts";

    private ChronoTopics() {
    }
}
