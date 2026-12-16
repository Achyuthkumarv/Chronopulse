package com.chronopulse.telemetry.detector;

import com.chronopulse.api.AnomalyAlert;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.telemetry.config.TelemetryProperties;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Per-step failure rate over a sliding window of one-second buckets, in <em>event time</em>.
 *
 * <p>Event time (the {@code timestamp} inside each event) rather than arrival time matters when
 * events arrive late in a burst, for example when the server's outbox drains after a Kafka outage:
 * arrival time would squeeze an hour of failures into one window and raise a false alert.
 *
 * <p>State lives in memory, but it survives a restart and a rollback (plan/phase-11, 11c):
 * <ul>
 *   <li>{@link #warmUp} replays the last window of attempts from the execution log and restores the
 *       cooldowns from the stored alerts, so a restart neither forgets four failures nor re-alerts.
 *   <li>{@link #undo} takes an event back out when the transaction that counted it rolls back; the
 *       event is then redelivered and must be counted once, not twice.
 * </ul>
 *
 * <p>It is per instance. That is fine for one instance; with several, each
 * sees only the partitions it owns, and because events are keyed by run, one step's attempts are
 * spread over all partitions. A multi-instance version would re-key the stream by step first (what
 * Kafka Streams calls a repartition) or compute the window from the shared minute table.
 */
public class SlidingWindowAnomalyDetector {

    private final int windowSeconds;
    private final int minSamples;
    private final double threshold;
    private final int cooldownSeconds;

    private final Map<String, TreeMap<Long, int[]>> windows = new HashMap<>(); // key -> second -> {attempts, failures}
    private final Map<String, Instant> lastAlert = new HashMap<>();

    public SlidingWindowAnomalyDetector(TelemetryProperties.Detector settings) {
        this.windowSeconds = settings.windowSeconds();
        this.minSamples = settings.minSamples();
        this.threshold = settings.failureRateThreshold();
        this.cooldownSeconds = settings.cooldownSeconds();
    }

    /** Attempts and failures currently inside one step's window. */
    public record WindowCounts(int attempts, int failures) {
    }

    /**
     * Rebuilds the state after a restart, raising no alerts: counts the attempt-ending events of the
     * last window and remembers each step's latest failure-rate alert.
     *
     * @param recentAttempts attempt-ending events, oldest first
     * @param lastRateAlerts per {@code workflow:step}, the event time of its latest failure-rate alert
     */
    public synchronized void warmUp(List<TelemetryEvent> recentAttempts, Map<String, Instant> lastRateAlerts) {
        recentAttempts.forEach(this::count);
        lastRateAlerts.forEach((key, at) -> lastAlert.merge(key, at, (a, b) -> a.isAfter(b) ? a : b));
    }

    /** Feeds one event and returns the alert it raises, if any. */
    public synchronized Optional<AnomalyAlert> onEvent(TelemetryEvent event) {
        WindowCounts counts = count(event);
        if (counts == null) {
            return Optional.empty();
        }
        String key = key(event);
        double rate = counts.attempts() == 0 ? 0 : (double) counts.failures() / counts.attempts();

        if (event.eventType() == TelemetryEventType.TASK_DEAD_LETTER) {
            return Optional.of(alert(AnomalyAlert.Type.DEAD_LETTER, event, counts, rate));
        }
        if (counts.attempts() >= minSamples && rate >= threshold && cooledDown(key, event.timestamp())) {
            lastAlert.put(key, event.timestamp());
            return Optional.of(alert(AnomalyAlert.Type.FAILURE_RATE_BREACH, event, counts, rate));
        }
        return Optional.empty();
    }

    /**
     * Takes back an event that {@link #onEvent} counted, because the transaction that processed it
     * rolled back. If it raised a failure-rate alert, the cooldown that alert started is dropped too:
     * the alert was never committed, so the redelivered event may raise it again.
     */
    public synchronized void undo(TelemetryEvent event) {
        if (!event.eventType().endsAttempt()) {
            return;
        }
        String key = key(event);
        TreeMap<Long, int[]> buckets = windows.get(key);
        int[] bucket = buckets == null ? null : buckets.get(event.timestamp().getEpochSecond());
        if (bucket != null && bucket[0] > 0) {
            bucket[0]--;
            if (event.eventType().failedAttempt() && bucket[1] > 0) {
                bucket[1]--;
            }
        }
        lastAlert.remove(key, event.timestamp());
    }

    /** What one step's window holds right now. */
    public synchronized WindowCounts counts(String workflowName, String stepKey) {
        TreeMap<Long, int[]> buckets = windows.getOrDefault(workflowName + ":" + stepKey, new TreeMap<>());
        return sum(buckets);
    }

    /** Adds an attempt-ending event to its window; null when it is not one or arrived too late to count. */
    private WindowCounts count(TelemetryEvent event) {
        if (!event.eventType().endsAttempt()) {
            return null;
        }
        TreeMap<Long, int[]> buckets = windows.computeIfAbsent(key(event), k -> new TreeMap<>());
        long second = event.timestamp().getEpochSecond();
        long newest = Math.max(second, buckets.isEmpty() ? second : buckets.lastKey());
        if (second <= newest - windowSeconds) {
            return null; // older than the window: too late to matter
        }
        int[] bucket = buckets.computeIfAbsent(second, s -> new int[2]);
        bucket[0]++;
        if (event.eventType().failedAttempt()) {
            bucket[1]++;
        }
        buckets.headMap(newest - windowSeconds, true).clear(); // keep (newest - window, newest]
        return sum(buckets);
    }

    private static WindowCounts sum(TreeMap<Long, int[]> buckets) {
        int attempts = 0;
        int failures = 0;
        for (int[] counts : buckets.values()) {
            attempts += counts[0];
            failures += counts[1];
        }
        return new WindowCounts(attempts, failures);
    }

    private static String key(TelemetryEvent event) {
        return event.workflowName() + ":" + event.stepKey();
    }

    private boolean cooledDown(String key, Instant now) {
        Instant previous = lastAlert.get(key);
        return previous == null || !now.isBefore(previous.plusSeconds(cooldownSeconds));
    }

    private AnomalyAlert alert(AnomalyAlert.Type type, TelemetryEvent event, WindowCounts counts, double rate) {
        return new AnomalyAlert(UUID.randomUUID(), type, event.workflowName(), event.stepKey(), windowSeconds,
                counts.attempts(), counts.failures(), rate, event, Instant.now());
    }
}
