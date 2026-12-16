package com.chronopulse.server.service;

import com.chronopulse.api.RunSummaryView;
import com.chronopulse.api.TaskView;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.api.TriggerRunRequest;
import com.chronopulse.api.TriggerRunResponse;
import com.chronopulse.api.WorkflowRunView;
import com.chronopulse.server.domain.IdempotencyConflictException;
import com.chronopulse.server.domain.InvalidTriggerException;
import com.chronopulse.server.domain.RunFinishedException;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.RunNotFoundException;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.WorkflowDefinition;
import com.chronopulse.server.domain.WorkflowNotFoundException;
import com.chronopulse.server.domain.WorkflowPausedException;
import com.chronopulse.server.domain.WorkflowRun;
import com.chronopulse.server.engine.MaterializedRun;
import com.chronopulse.server.engine.RunMaterializer;
import com.chronopulse.server.json.JsonCodec;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.TaskExecutionRepository.CancelledTask;
import com.chronopulse.server.repository.WorkflowDefinitionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import com.chronopulse.server.telemetry.Events;
import com.chronopulse.server.telemetry.TelemetryPublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Manual triggers, cancelling, and run queries. */
@Service
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);

    /** How far ahead a run may be booked. Further than this is almost certainly a mistake (a wrong year). */
    public static final Duration MAX_START_DELAY = Duration.ofDays(366);

    /** Waits before retrying a cancel that lost a deadlock against a finishing task. */
    private static final List<Duration> CANCEL_RETRY_DELAYS = List.of(Duration.ofMillis(100), Duration.ofMillis(300));

    private final WorkflowDefinitionRepository definitions;
    private final WorkflowRunRepository runs;
    private final TaskExecutionRepository tasks;
    private final RunMaterializer materializer;
    private final TelemetryPublisher telemetry;
    private final TransactionTemplate tx;
    private final JsonCodec json;

    public RunService(WorkflowDefinitionRepository definitions, WorkflowRunRepository runs,
                      TaskExecutionRepository tasks, RunMaterializer materializer, TelemetryPublisher telemetry,
                      TransactionTemplate tx, JsonCodec json) {
        this.definitions = definitions;
        this.runs = runs;
        this.tasks = tasks;
        this.materializer = materializer;
        this.telemetry = telemetry;
        this.tx = tx;
        this.json = json;
    }

    /** Creates a run of the current version that starts now. */
    @Transactional
    public TriggerRunResponse trigger(String workflowName, String idempotencyKey, Map<String, Object> input) {
        return trigger(workflowName, idempotencyKey, new TriggerRunRequest(input));
    }

    /**
     * Creates a run of the current version, now or later. With an idempotency key, repeating the call
     * returns the first run instead of creating another; the database's unique constraint is what
     * guarantees that, even for two simultaneous calls. So "book this for Friday" is safe to retry.
     *
     * <p>A later start ({@code runAt} or {@code delay}) only sets when the root tasks become due. A
     * time in the past means now.
     */
    @Transactional
    public TriggerRunResponse trigger(String workflowName, String idempotencyKey, TriggerRunRequest request) {
        Instant startsAt = startTime(request, Instant.now());
        WorkflowDefinition definition = definitions.findLatest(workflowName)
                .orElseThrow(() -> new WorkflowNotFoundException(workflowName));
        if (!definition.active()) {
            throw new WorkflowPausedException(workflowName);
        }
        String key = idempotencyKey == null || idempotencyKey.isBlank() ? null : idempotencyKey;
        MaterializedRun run = materializer.materialize(definition, key, json.write(request.input()), startsAt);
        if (!run.created() && !run.workflowName().equals(workflowName)) {
            throw new IdempotencyConflictException(key, run.workflowName());
        }
        return new TriggerRunResponse(run.runId(), run.workflowName(), run.status(), !run.created(), run.startsAt());
    }

    /** When a requested run starts: null for now, otherwise the future instant asked for. */
    static Instant startTime(TriggerRunRequest request, Instant now) {
        if (request.runAt() != null && request.delay() != null) {
            throw new InvalidTriggerException("Give runAt or delay, not both");
        }
        Instant at = request.runAt();
        if (request.delay() != null) {
            if (request.delay().isNegative()) {
                throw new InvalidTriggerException("delay must not be negative, got " + request.delay());
            }
            at = now.plus(request.delay());
        }
        if (at == null || !at.isAfter(now)) {
            return null; // now (a past time also means now)
        }
        if (at.isAfter(now.plus(MAX_START_DELAY))) {
            throw new InvalidTriggerException("A run can start at most " + MAX_START_DELAY.toDays()
                    + " days ahead; " + at + " is further");
        }
        return at;
    }

    /**
     * Stops a run: the run and every task that has not finished become CANCELLED (see
     * {@link TaskExecutionRepository#cancelUnfinished}). Steps already running are not interrupted;
     * their results are refused because their fencing token is out of date.
     *
     * <p>The run row is locked first, which serializes this with the run finishing on its own: if
     * the last task completes first, the cancel sees a COMPLETED run and refuses with 409. A task
     * finishing at the same moment locks its own row and then the run row, the opposite order, so
     * Postgres may abort one of the two as a deadlock. A finishing task is retried by the task
     * runner; a cancel is retried here.
     *
     * @throws RunFinishedException if the run is no longer RUNNING
     */
    public WorkflowRunView cancel(UUID runId) {
        for (int attempt = 0; ; attempt++) {
            try {
                tx.executeWithoutResult(status -> cancelOnce(runId));
                return run(runId);
            } catch (PessimisticLockingFailureException e) {
                if (attempt >= CANCEL_RETRY_DELAYS.size()) {
                    throw e;
                }
                log.info("Cancel of run {} lost a lock race ({}); retrying", runId, e.getClass().getSimpleName());
                sleep(CANCEL_RETRY_DELAYS.get(attempt));
            }
        }
    }

    private void cancelOnce(UUID runId) {
        WorkflowRun run = runs.findByIdForUpdate(runId).orElseThrow(() -> new RunNotFoundException(runId));
        if (run.status() != RunStatus.RUNNING) {
            throw new RunFinishedException(runId, run.status());
        }
        List<CancelledTask> cancelled = tasks.cancelUnfinished(runId);
        runs.cancel(runId);
        cancelled.forEach(t -> telemetry.emit(Events.task(TelemetryEventType.TASK_CANCELLED, run.workflowName(),
                runId, t.id(), t.stepKey(), null, null, null, "CANCELLED", "Cancelled while " + t.previousStatus(),
                null)));
        telemetry.emit(Events.run(TelemetryEventType.RUN_CANCELLED, runId, run.workflowName(), "CANCELLED",
                "Cancelled"));
        log.info("Run {} of {} cancelled; {} unfinished task(s) cancelled", runId, run.workflowName(),
                cancelled.size());
    }

    private static void sleep(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying a cancel", e);
        }
    }

    @Transactional(readOnly = true)
    public WorkflowRunView run(UUID runId) {
        WorkflowRun run = runs.findById(runId).orElseThrow(() -> new RunNotFoundException(runId));
        List<TaskView> taskViews = tasks.findByRunId(runId).stream().map(this::toView).toList();
        // A delayed run's started_at is its booked start; until then it is "waiting until".
        Instant scheduledFor = run.status() == RunStatus.RUNNING && run.startedAt().isAfter(Instant.now())
                ? run.startedAt() : null;
        return new WorkflowRunView(run.id(), run.workflowName(), run.status().name(), run.failureReason(),
                run.idempotencyKey(),
                json.readMap(run.sharedContext()), run.startedAt(), run.finishedAt(), taskViews, scheduledFor);
    }

    @Transactional(readOnly = true)
    public List<RunSummaryView> recentRuns(String workflowName, int limit) {
        if (definitions.findLatest(workflowName).isEmpty()) {
            throw new WorkflowNotFoundException(workflowName);
        }
        return runs.findRecentByWorkflowName(workflowName, limit).stream()
                .map(r -> new RunSummaryView(r.id(), r.workflowName(), r.status().name(), r.idempotencyKey(),
                        r.startedAt(), r.finishedAt()))
                .toList();
    }

    private TaskView toView(TaskExecution t) {
        return new TaskView(t.id(), t.stepKey(), t.status().name(), t.dependsOn(), t.attemptCount(),
                t.maxRetries(), t.workerId(), json.readMap(t.inputPayload()), json.readMap(t.outputPayload()),
                t.lastError(), t.scheduledAt(), t.startedAt(), t.finishedAt());
    }
}
