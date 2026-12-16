package com.chronopulse.server.engine;

import com.chronopulse.server.domain.TaskExecution;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The worker loop (spec 2.2 step 3, 3.4): lease due tasks and run each on its own virtual thread.
 *
 * <p>A {@link Semaphore} bounds how many tasks run at once. Permits are taken <em>before</em>
 * leasing and only as many tasks are leased as permits were obtained (gap G6). Leasing first and
 * then discovering there is no capacity would strand a leased task, unexecuted, until its lease
 * expired.
 */
public class WorkerPoller implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(WorkerPoller.class);

    private final LeaseService leases;
    private final TaskRunner runner;
    private final String workerId;
    private final int batchSize;
    private final int leaseSeconds;
    private final Semaphore permits;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public WorkerPoller(LeaseService leases, TaskRunner runner, String workerId,
                        int maxConcurrency, int batchSize, int leaseSeconds) {
        this.leases = leases;
        this.runner = runner;
        this.workerId = workerId;
        this.batchSize = batchSize;
        this.leaseSeconds = leaseSeconds;
        this.permits = new Semaphore(maxConcurrency);
    }

    @Scheduled(fixedDelayString = "${chronopulse.worker.poll-interval-ms:200}")
    void scheduledPoll() {
        poll();
    }

    /**
     * One poll: reserve capacity, lease at most that many tasks, start them.
     *
     * @return how many tasks were leased and started
     */
    public int poll() {
        int wanted = Math.min(batchSize, permits.availablePermits());
        if (wanted <= 0 || !permits.tryAcquire(wanted)) {
            return 0;
        }
        List<TaskExecution> leased;
        try {
            leased = leases.lease(workerId, wanted, leaseSeconds);
        } catch (RuntimeException e) {
            permits.release(wanted);
            log.error("Lease query failed", e);
            return 0;
        }
        permits.release(wanted - leased.size()); // give back what the database could not fill

        for (TaskExecution task : leased) {
            try {
                executor.submit(() -> {
                    try {
                        runner.run(task);
                    } finally {
                        permits.release();
                    }
                });
            } catch (RejectedExecutionException e) {
                permits.release();
                log.warn("Shutting down: task {} stays LEASED until its lease expires", task.id());
            }
        }
        return leased.size();
    }

    public int availablePermits() {
        return permits.availablePermits();
    }

    /** Stops taking work and gives in-flight tasks up to one lease length to finish. */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(leaseSeconds, TimeUnit.SECONDS)) {
                log.warn("In-flight tasks did not finish within {} s; interrupting them", leaseSeconds);
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
