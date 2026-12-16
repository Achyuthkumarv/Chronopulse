package com.chronopulse.server.engine;

import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.dag.RunLifecycleService;
import com.chronopulse.server.metrics.ChronoMetrics;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.TaskExecutionRepository.ExpiredTask;
import com.chronopulse.server.repository.WorkflowRunRepository;
import com.chronopulse.server.telemetry.Events;
import com.chronopulse.server.telemetry.TelemetryPublisher;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Crash recovery (spec 2.2 step 4): a lease that is not renewed in time means its worker died, hung
 * or lost the network. The reaper puts such tasks back to PENDING with backoff, or dead-letters them
 * on their final attempt. It is the only code allowed to move a task out of LEASED without the
 * lease's fencing token; the token bump on the next lease is what makes the old worker's late
 * result harmless.
 */
public class LeaseReaper {

    private static final Logger log = LoggerFactory.getLogger(LeaseReaper.class);

    public record ReapResult(int requeued, int deadLettered) {
    }

    private final TaskExecutionRepository tasks;
    private final WorkflowRunRepository runs;
    private final RunLifecycleService lifecycle;
    private final TelemetryPublisher telemetry;
    private final TransactionTemplate tx;
    private final ChronoMetrics metrics;
    private final BackoffPolicy backoff;
    private final int batchSize;

    public LeaseReaper(TaskExecutionRepository tasks, WorkflowRunRepository runs, RunLifecycleService lifecycle,
                       TelemetryPublisher telemetry, TransactionTemplate tx, ChronoMetrics metrics,
                       BackoffPolicy backoff, int batchSize) {
        this.tasks = tasks;
        this.runs = runs;
        this.lifecycle = lifecycle;
        this.telemetry = telemetry;
        this.tx = tx;
        this.metrics = metrics;
        this.backoff = backoff;
        this.batchSize = batchSize;
    }

    private void emitEvents(List<ExpiredTask> requeued, List<ExpiredTask> dead) {
        if (requeued.isEmpty() && dead.isEmpty()) {
            return;
        }
        Map<UUID, String> names = runs.workflowNames(
                Stream.concat(requeued.stream(), dead.stream()).map(ExpiredTask::workflowRunId).toList());
        requeued.forEach(t -> telemetry.emit(Events.task(TelemetryEventType.LEASE_EXPIRED, names.get(t.workflowRunId()),
                t.workflowRunId(), t.id(), t.stepKey(), t.attemptCount(), t.attemptStartedAt(), t.workerId(), "PENDING",
                "Lease expired: worker " + t.workerId() + " stopped reporting", null)));
        dead.forEach(t -> telemetry.emit(Events.task(TelemetryEventType.TASK_DEAD_LETTER, names.get(t.workflowRunId()),
                t.workflowRunId(), t.id(), t.stepKey(), t.attemptCount(), t.attemptStartedAt(), t.workerId(),
                "DEAD_LETTER", "Lease expired on the final attempt: worker " + t.workerId() + " stopped reporting", null)));
    }

    @Scheduled(fixedDelayString = "${chronopulse.reaper.interval-ms:5000}")
    void scheduledReap() {
        reap();
    }

    public ReapResult reap() {
        try {
            ReapResult result = tx.execute(status -> {
                List<ExpiredTask> requeued = tasks.requeueExpiredLeases(batchSize,
                        backoff.base().toMillis() / 1000.0, backoff.cap().toMillis() / 1000.0, backoff.jitter());
                List<ExpiredTask> dead = tasks.deadLetterExpiredLeases(batchSize);
                emitEvents(requeued, dead);
                // Lock runs in a fixed order, so two reapers can never deadlock on each other.
                dead.stream().map(ExpiredTask::workflowRunId).distinct().sorted().forEach(lifecycle::onTaskTerminal);

                requeued.forEach(t -> log.warn("Reclaimed {} (task {}) after its lease expired on attempt {}; retrying",
                        t.stepKey(), t.id(), t.attemptCount()));
                dead.forEach(t -> log.warn("Dead-lettered {} (task {}): its lease expired on the final attempt {}",
                        t.stepKey(), t.id(), t.attemptCount()));
                return new ReapResult(requeued.size(), dead.size());
            });
            metrics.leasesReaped(result.requeued(), result.deadLettered());
            return result;
        } catch (RuntimeException e) {
            log.error("Reaper pass failed; retrying next pass", e);
            return new ReapResult(0, 0);
        }
    }

}
