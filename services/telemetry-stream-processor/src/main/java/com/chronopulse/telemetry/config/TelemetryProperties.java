package com.chronopulse.telemetry.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param detector           when a step's failures become an alert
 * @param eventRetentionDays how long the execution log ({@code execution_events}) is kept; it is also
 *                           what recognises a redelivered event, so keep it at least as long as the
 *                           telemetry topic keeps events (7 days)
 * @param retentionDays      how long alerts and per-minute metrics are kept
 */
@ConfigurationProperties("telemetry")
public record TelemetryProperties(
        @DefaultValue Detector detector,
        @DefaultValue("7") int eventRetentionDays,
        @DefaultValue("30") int retentionDays) {

    /**
     * Alert when, within the last {@code windowSeconds}, a step had at least {@code minSamples}
     * attempts and at least {@code failureRateThreshold} of them failed; then stay quiet for that
     * step for {@code cooldownSeconds}. Dead letters always alert.
     */
    public record Detector(
            @DefaultValue("60") int windowSeconds,
            @DefaultValue("5") int minSamples,
            @DefaultValue("0.5") double failureRateThreshold,
            @DefaultValue("60") int cooldownSeconds) {
    }
}
