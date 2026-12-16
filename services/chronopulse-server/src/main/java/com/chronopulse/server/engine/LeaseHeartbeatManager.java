package com.chronopulse.server.engine;

import com.chronopulse.server.domain.StaleFencingTokenException;
import com.chronopulse.server.domain.TaskNotFoundException;
import com.chronopulse.server.repository.TaskExecutionRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the leases of in-flight tasks alive (spec 3.1 LeaseHeartbeatManager, gap G5).
 *
 * <p>The lease is a crash detector: as long as this instance renews it, the reaper leaves the task
 * alone, however long the step takes. If the instance dies or hangs, renewals stop and the lease
 * runs out. The renewal interval must sit well below half the lease, so that one slow or missed
 * renewal (a GC pause, a busy database) does not get a healthy task reclaimed.
 *
 * <p>The loop runs on its own timer thread, not as a {@code @Scheduled} method. At shutdown Spring
 * stops every {@code @Scheduled} loop <em>before</em> it destroys beans, and the worker poller drains
 * its in-flight tasks while it is being destroyed. With {@code @Scheduled} the renewals would stop
 * during that drain and the draining tasks would lose their leases (B5 in plan/phase-11, proven by
 * {@code ScheduledLoopsAtShutdownTest}). The poller depends on this bean, so Spring destroys the
 * poller first: {@link #close()} runs only after the drain is over.
 */
public class LeaseHeartbeatManager implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(LeaseHeartbeatManager.class);

    private final TaskExecutionRepository tasks;
    private final int leaseSeconds;
    private final Map<UUID, Long> inFlight = new ConcurrentHashMap<>();
    private ScheduledExecutorService timer;

    public LeaseHeartbeatManager(TaskExecutionRepository tasks, int leaseSeconds) {
        this.tasks = tasks;
        this.leaseSeconds = leaseSeconds;
    }

    public void track(UUID taskId, long fencingToken) {
        inFlight.put(taskId, fencingToken);
    }

    /**
     * Stops renewing one attempt's lease. Matching on the token matters: if this attempt was
     * reclaimed and the same task is already running again here under a newer token, the old
     * attempt finishing must not stop the new attempt's heartbeats.
     */
    public void untrack(UUID taskId, long fencingToken) {
        inFlight.remove(taskId, fencingToken);
    }

    public int trackedCount() {
        return inFlight.size();
    }

    /** Starts renewing every {@code interval}. Tests leave it stopped and call {@link #beat()} themselves. */
    public synchronized void start(Duration interval) {
        if (timer != null) {
            return;
        }
        timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("chronopulse-heartbeat").daemon()
                .factory());
        long ms = interval.toMillis();
        timer.scheduleWithFixedDelay(this::beat, ms, ms, TimeUnit.MILLISECONDS);
    }

    /**
     * Stops the renewals. Called by Spring after the worker poller has finished draining.
     *
     * <p>Waits for a beat that is already running, so that no renewal lands after this returns.
     * {@code shutdown()} (not {@code shutdownNow()}) cancels the future beats but lets the current one
     * finish its UPDATE instead of interrupting it halfway.
     */
    @Override
    public void close() {
        ScheduledExecutorService stopping;
        synchronized (this) {
            stopping = timer;
            timer = null;
        }
        if (stopping == null) {
            return;
        }
        stopping.shutdown();
        try {
            if (!stopping.awaitTermination(5, TimeUnit.SECONDS)) {
                stopping.shutdownNow();
            }
        } catch (InterruptedException e) {
            stopping.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Renews every tracked lease in one statement.
     *
     * @return how many leases were renewed
     */
    public int beat() {
        Map<UUID, Long> snapshot = Map.copyOf(inFlight);
        if (snapshot.isEmpty()) {
            return 0;
        }
        Set<UUID> renewed;
        try {
            renewed = new HashSet<>(tasks.extendLeases(snapshot, leaseSeconds));
        } catch (RuntimeException e) {
            log.error("Heartbeat failed for {} lease(s); retrying next beat", snapshot.size(), e);
            return 0;
        }
        snapshot.forEach((taskId, token) -> {
            if (!renewed.contains(taskId) && inFlight.remove(taskId, token)) {
                log.warn("Lost the lease on task {} (token {}): it was reclaimed, so its result will be discarded",
                        taskId, token);
            }
        });
        return renewed.size();
    }

    /** One renewal requested over HTTP by a client doing long asynchronous work. */
    public Instant renew(UUID taskId, long fencingToken) {
        return tasks.extendLease(taskId, fencingToken, leaseSeconds).orElseThrow(() -> {
            tasks.findById(taskId).orElseThrow(() -> new TaskNotFoundException(taskId));
            return new StaleFencingTokenException(taskId, fencingToken);
        });
    }
}
