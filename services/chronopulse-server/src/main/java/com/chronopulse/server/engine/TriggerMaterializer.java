package com.chronopulse.server.engine;

import com.chronopulse.api.OverlapPolicy;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.config.ChronoProperties;
import com.chronopulse.server.domain.WorkflowDefinition;
import com.chronopulse.server.repository.WorkflowDefinitionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import com.chronopulse.server.service.ScheduleCalculator;
import com.chronopulse.server.telemetry.Events;
import com.chronopulse.server.telemetry.TelemetryPublisher;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The cron loop (spec 2.2 step 2): finds definitions whose {@code next_run_at} has passed, creates a
 * run for each, and moves {@code next_run_at} to the following tick.
 *
 * <p>A definition whose overlap policy is SKIP fires nothing while an earlier run of the workflow is
 * still going: the tick is logged, reported as a RUN_SKIPPED event on that earlier run, and the
 * schedule moves on to the following tick as usual.
 *
 * <p>Each definition is fired in its own short transaction: lock it with SKIP LOCKED, materialize,
 * advance, commit. So any number of server instances can run this loop and each tick fires exactly
 * once, and one broken definition cannot block the others.
 */
@Component
public class TriggerMaterializer {

    private static final Logger log = LoggerFactory.getLogger(TriggerMaterializer.class);

    private final WorkflowDefinitionRepository definitions;
    private final WorkflowRunRepository runs;
    private final RunMaterializer runMaterializer;
    private final TelemetryPublisher telemetry;
    private final ScheduleCalculator schedule;
    private final TransactionTemplate tx;
    private final int batchSize;

    public TriggerMaterializer(WorkflowDefinitionRepository definitions, WorkflowRunRepository runs,
                               RunMaterializer runMaterializer, TelemetryPublisher telemetry,
                               ScheduleCalculator schedule, TransactionTemplate tx, ChronoProperties properties) {
        this.definitions = definitions;
        this.runs = runs;
        this.runMaterializer = runMaterializer;
        this.telemetry = telemetry;
        this.schedule = schedule;
        this.tx = tx;
        this.batchSize = properties.materializer().batchSize();
    }

    @Scheduled(fixedDelayString = "${chronopulse.materializer.poll-interval-ms:1000}")
    void scheduledTick() {
        tick();
    }

    /**
     * Fires every due definition, up to the batch size.
     *
     * @return how many definitions fired
     */
    public int tick() {
        Set<UUID> failed = new HashSet<>();
        int fired = 0;
        while (fired + failed.size() < batchSize) {
            AtomicReference<UUID> attempted = new AtomicReference<>();
            try {
                Boolean firedOne = tx.execute(status -> fireNextDue(failed, attempted));
                if (!Boolean.TRUE.equals(firedOne)) {
                    break; // nothing (else) is due
                }
                fired++;
            } catch (RuntimeException e) {
                if (attempted.get() == null) {
                    log.error("Materializer pass failed before locking a definition", e);
                    break;
                }
                // Rolled back: the definition is still due. Skip it for the rest of this pass only.
                failed.add(attempted.get());
                log.error("Could not materialize definition {}; it stays due and is retried next pass",
                        attempted.get(), e);
            }
        }
        return fired;
    }

    /** The idempotency key of the run a cron tick creates: {@code cron:<workflowName>:<fireTime>}. */
    public static String cronKey(String workflowName, Instant fireTime) {
        return "cron:" + workflowName + ":" + fireTime;
    }

    private boolean fireNextDue(Set<UUID> skip, AtomicReference<UUID> attempted) {
        Optional<WorkflowDefinition> due = definitions.lockNextDue(skip);
        if (due.isEmpty()) {
            return false;
        }
        WorkflowDefinition definition = due.get();
        attempted.set(definition.id());
        Instant fireTime = definition.nextRunAt();

        // The key makes a tick idempotent even if two passes ever saw the same fire time. It names the
        // workflow, not the version, so a tick carried over to a new version cannot run twice.
        String idempotencyKey = cronKey(definition.workflowName(), fireTime);
        Optional<UUID> stillRunning = definition.overlap() == OverlapPolicy.SKIP
                ? runs.findStartedRunning(definition.workflowName())
                : Optional.empty();
        String outcome;
        if (stillRunning.isPresent()) {
            String reason = "Cron tick " + fireTime + " skipped: this run was still going (overlap SKIP)";
            telemetry.emit(Events.run(TelemetryEventType.RUN_SKIPPED, stillRunning.get(), definition.workflowName(),
                    "RUNNING", reason));
            outcome = "skipped, run " + stillRunning.get() + " still running";
        } else {
            MaterializedRun run = runMaterializer.materialize(definition, idempotencyKey, "{}");
            outcome = "run " + run.runId();
        }

        // Misfire policy (gap G3): next tick after now, never one run per missed tick.
        Instant now = Instant.now();
        Instant next = schedule.next(definition.cronExpression(), definition.timezone(),
                now.isAfter(fireTime) ? now : fireTime);
        definitions.updateNextRunAt(definition.id(), next);

        log.info("Cron fired {} v{} (due {}) -> {}; next at {}",
                definition.workflowName(), definition.version(), fireTime, outcome, next);
        return true;
    }
}
