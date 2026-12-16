package com.chronopulse.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Every {@code chronopulse.*} setting of the server, with its default.
 *
 * @param workerId     identity written to {@code task_executions.worker_id}; blank means
 *                     {@code <hostname>-<random>}, which keeps two JVMs on one host distinct
 * @param scheduling   switches the background loops on or off (tests switch them off and drive them by hand)
 * @param materializer the cron loop that turns due definitions into runs
 * @param worker       the loop that leases and executes tasks
 * @param dispatch     how tasks are sent to the services that own them
 * @param retry        backoff between attempts of a failing task
 * @param reaper       the loop that reclaims expired leases
 * @param telemetry    the event outbox and its publisher
 */
@ConfigurationProperties("chronopulse")
public record ChronoProperties(
        String workerId,
        @DefaultValue Scheduling scheduling,
        @DefaultValue Materializer materializer,
        @DefaultValue Worker worker,
        @DefaultValue Dispatch dispatch,
        @DefaultValue Retry retry,
        @DefaultValue Reaper reaper,
        @DefaultValue Telemetry telemetry) {

    public record Scheduling(@DefaultValue("true") boolean enabled) {
    }

    /**
     * @param pollIntervalMs pause between two materializer passes
     * @param batchSize      most definitions fired (or failed) in one pass
     */
    public record Materializer(
            @DefaultValue("1000") long pollIntervalMs,
            @DefaultValue("50") int batchSize) {
    }

    /**
     * @param maxConcurrency tasks this instance executes at once (semaphore permits)
     * @param batchSize      most tasks leased per poll
     * @param pollIntervalMs pause between two polls
     * @param leaseSeconds   how long a lease lasts before the reaper may reclaim the task
     * @param heartbeatMs    how often in-flight leases are renewed; keep it well under half the lease
     */
    public record Worker(
            @DefaultValue("200") int maxConcurrency,
            @DefaultValue("50") int batchSize,
            @DefaultValue("200") long pollIntervalMs,
            @DefaultValue("30") int leaseSeconds,
            @DefaultValue("10000") long heartbeatMs) {
    }

    /**
     * @param hmacSecret       shared with every client to sign dispatches
     * @param connectTimeoutMs TCP connect timeout; the per-task {@code timeout_ms} bounds the whole call
     */
    public record Dispatch(
            @DefaultValue(Dispatch.DEV_SECRET) String hmacSecret,
            @DefaultValue("2000") int connectTimeoutMs) {

        public static final String DEV_SECRET = "local-dev-secret";
    }

    /**
     * Delay before attempt n+1 = min(cap, base * 2^(n-1)), randomly stretched or shrunk by up to
     * {@code jitter} (0.2 = plus or minus 20 %).
     */
    public record Retry(
            @DefaultValue("2000") long baseMs,
            @DefaultValue("300000") long capMs,
            @DefaultValue("0.2") double jitter) {
    }

    /**
     * @param intervalMs pause between two reaper passes
     * @param batchSize  most expired leases handled per pass
     */
    public record Reaper(
            @DefaultValue("5000") long intervalMs,
            @DefaultValue("500") int batchSize) {
    }

    /**
     * @param enabled           write events to the outbox at all
     * @param publishIntervalMs pause between two outbox passes when the backlog is empty
     * @param batchSize         events sent to Kafka per transaction
     * @param retentionHours    how long published events stay in the outbox table
     */
    public record Telemetry(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("500") long publishIntervalMs,
            @DefaultValue("200") int batchSize,
            @DefaultValue("24") int retentionHours) {
    }
}
