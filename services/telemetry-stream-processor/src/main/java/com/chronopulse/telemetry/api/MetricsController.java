package com.chronopulse.telemetry.api;

import com.chronopulse.telemetry.config.TelemetryProperties;
import com.chronopulse.telemetry.store.TelemetryStore;
import com.chronopulse.telemetry.store.TelemetryStore.LoggedEvent;
import com.chronopulse.telemetry.store.TelemetryStore.MinuteBucket;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read API for dashboards and the RCA engine. */
@RestController
public class MetricsController {

    public record StepMetrics(String workflowName, String stepKey, int minutes, int attempts, int failures,
                              int deadLetters, double failureRate, long avgDurationMs, long maxDurationMs,
                              List<MinuteBucket> buckets) {
    }

    private final TelemetryStore store;
    private final TelemetryProperties properties;

    public MetricsController(TelemetryStore store, TelemetryProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    /** The alert rule in force, so dashboards draw the real threshold instead of a copy of it. */
    @GetMapping("/api/v1/detector")
    public TelemetryProperties.Detector detector() {
        return properties.detector();
    }

    /** A run's execution log, oldest first: every event the server published for it. */
    @GetMapping("/api/v1/runs/{runId}/events")
    public List<LoggedEvent> runEvents(@PathVariable UUID runId) {
        return store.eventsOfRun(runId);
    }

    @GetMapping("/api/v1/metrics/{workflow}/{step}")
    public StepMetrics stepMetrics(@PathVariable String workflow, @PathVariable String step,
                                   @RequestParam(defaultValue = "60") int minutes) {
        List<MinuteBucket> buckets = store.minutes(workflow, step, minutes);
        int attempts = buckets.stream().mapToInt(MinuteBucket::attempts).sum();
        int failures = buckets.stream().mapToInt(MinuteBucket::failures).sum();
        int dead = buckets.stream().mapToInt(MinuteBucket::deadLetters).sum();
        long durationSum = buckets.stream().mapToLong(MinuteBucket::durationSumMs).sum();
        long durationMax = buckets.stream().mapToLong(MinuteBucket::durationMaxMs).max().orElse(0);
        return new StepMetrics(workflow, step, minutes, attempts, failures, dead,
                attempts == 0 ? 0 : (double) failures / attempts, attempts == 0 ? 0 : durationSum / attempts,
                durationMax, buckets);
    }

    /** Recent alerts as stored, newest first. */
    @GetMapping(path = "/api/v1/alerts", produces = MediaType.APPLICATION_JSON_VALUE)
    public String recentAlerts(@RequestParam(defaultValue = "20") int limit) {
        return "[" + String.join(",", store.recentAlerts(Math.min(limit, 200))) + "]";
    }
}
