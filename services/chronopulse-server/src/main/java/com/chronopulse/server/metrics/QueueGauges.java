package com.chronopulse.server.metrics;

import com.chronopulse.server.engine.LeaseHeartbeatManager;
import com.chronopulse.server.engine.WorkerPoller;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Queue-depth gauges, refreshed every few seconds.
 *
 * <p>Each count filters on exactly one status, so Postgres can answer it from that status's partial
 * index ({@code idx_task_poll}, {@code idx_task_expired_leases}) without touching the millions of
 * historical rows. A single {@code GROUP BY status} over the table would scan all of them every
 * refresh: monitoring queries need index plans too.
 */
@Component
public class QueueGauges {

    private final JdbcClient jdbc;
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong due = new AtomicLong();
    private final AtomicLong leased = new AtomicLong();

    public QueueGauges(JdbcClient jdbc, MeterRegistry registry, WorkerPoller poller, LeaseHeartbeatManager heartbeats) {
        this.jdbc = jdbc;
        Gauge.builder("chronopulse.tasks.pending", pending, AtomicLong::get)
                .description("PENDING tasks, including those waiting out a retry backoff").register(registry);
        Gauge.builder("chronopulse.tasks.due", due, AtomicLong::get)
                .description("PENDING tasks whose time has come: the real backlog").register(registry);
        Gauge.builder("chronopulse.tasks.leased", leased, AtomicLong::get)
                .description("Tasks currently leased by any worker").register(registry);
        Gauge.builder("chronopulse.worker.permits.available", poller, WorkerPoller::availablePermits)
                .description("Free execution slots on this instance").register(registry);
        Gauge.builder("chronopulse.worker.in_flight", heartbeats, LeaseHeartbeatManager::trackedCount)
                .description("Tasks this instance is executing right now").register(registry);
    }

    @Scheduled(fixedDelay = 5_000)
    public void refresh() {
        jdbc.sql("""
                        SELECT count(*) AS pending, count(*) FILTER (WHERE scheduled_at <= NOW()) AS due
                        FROM task_executions WHERE status = 'PENDING'
                        """)
                .query((rs, n) -> {
                    pending.set(rs.getLong("pending"));
                    due.set(rs.getLong("due"));
                    return null;
                })
                .list();
        leased.set(jdbc.sql("SELECT count(*) FROM task_executions WHERE status = 'LEASED'").query(Long.class).single());
    }
}
