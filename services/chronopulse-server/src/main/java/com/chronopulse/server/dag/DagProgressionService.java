package com.chronopulse.server.dag;

import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.domain.StaleFencingTokenException;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskNotFoundException;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.engine.BackoffPolicy;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import com.chronopulse.server.telemetry.Events;
import com.chronopulse.server.telemetry.TelemetryPublisher;
import com.chronopulse.server.util.Text;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Moves a workflow run forward when one of its tasks finishes an attempt. */
@Service
public class DagProgressionService {

    private static final int MAX_ERROR_CHARS = 4_000;
    private static final int MAX_STACK_TRACE_CHARS = 16_000;

    private final TaskExecutionRepository tasks;
    private final WorkflowRunRepository runs;
    private final RunLifecycleService lifecycle;
    private final BackoffPolicy backoff;
    private final TelemetryPublisher telemetry;

    public DagProgressionService(TaskExecutionRepository tasks, WorkflowRunRepository runs,
                                 RunLifecycleService lifecycle, BackoffPolicy backoff, TelemetryPublisher telemetry) {
        this.tasks = tasks;
        this.runs = runs;
        this.lifecycle = lifecycle;
        this.backoff = backoff;
        this.telemetry = telemetry;
    }

    /**
     * Completes a leased task and unblocks whatever now can run, all in one transaction
     * (spec 2.2 step 4 and 3.3 B).
     *
     * <p>The order of the statements is load-bearing:
     * <ol>
     *   <li>{@code complete} is guarded by the fencing token, so a zombie's result changes nothing.
     *   <li>{@code mergeSharedContext} updates the run row and so takes its lock. If two sibling
     *       tasks finish at the same moment, the second waits here until the first commits.
     *   <li>{@code unblockDependents} then runs with a fresh READ COMMITTED snapshot that includes
     *       the sibling's commit, so the last sibling to finish always sees "all dependencies done".
     *   <li>{@code onTaskTerminal} finishes the run if this was its last task.
     * </ol>
     * Swap steps 2 and 3 and two siblings can each see the other as unfinished, leaving their common
     * dependent BLOCKED forever. {@code DagUnblockConcurrencyTest} reproduces exactly that interleaving.
     *
     * @throws TaskNotFoundException if no such task exists
     * @throws StaleFencingTokenException if the token is not the current lease's token or the task
     *     is not LEASED; nothing has been changed in that case
     */
    @Transactional
    public CompletionResult completeTask(UUID taskId, long fencingToken, String outputJson) {
        TaskExecution task = tasks.findById(taskId).orElseThrow(() -> new TaskNotFoundException(taskId));
        String output = (outputJson == null || outputJson.isBlank()) ? "{}" : outputJson;

        if (tasks.complete(taskId, fencingToken, output) == 0) {
            throw new StaleFencingTokenException(taskId, fencingToken);
        }
        runs.mergeSharedContext(task.workflowRunId(), task.stepKey(), output);
        var unblocked = tasks.unblockDependents(task.workflowRunId());
        String workflow = runs.workflowName(task.workflowRunId());
        telemetry.emit(Events.task(TelemetryEventType.TASK_COMPLETED, workflow, task, "COMPLETED", null, null));
        unblocked.forEach(next -> telemetry.emit(Events.task(TelemetryEventType.TASK_UNBLOCKED, workflow,
                task.workflowRunId(), next.id(), next.stepKey(), null, null, null, "PENDING", null, null)));
        lifecycle.onTaskTerminal(task.workflowRunId());

        return new CompletionResult(taskId, task.workflowRunId(), unblocked.size());
    }

    /**
     * Records a failed attempt. With retries left, the task goes back to PENDING after an
     * exponential backoff; otherwise it is dead-lettered and its run is wound down (gap G10:
     * {@code max_retries} counts retries, so 3 allows four attempts).
     *
     * @throws StaleFencingTokenException if the lease is no longer current; nothing changed
     */
    @Transactional
    public FailureOutcome failTask(UUID taskId, long fencingToken, String error, String stackTrace) {
        TaskExecution task = tasks.findById(taskId).orElseThrow(() -> new TaskNotFoundException(taskId));
        if (task.status() != TaskStatus.LEASED || task.fencingToken() != fencingToken) {
            throw new StaleFencingTokenException(taskId, fencingToken);
        }
        String safeError = Text.truncate(error, MAX_ERROR_CHARS);
        String safeTrace = Text.truncate(stackTrace, MAX_STACK_TRACE_CHARS);

        // attempt_count cannot change while this lease is current (only leasing bumps it, together
        // with the token), and the UPDATEs below are guarded by the token, so this read is safe.
        if (task.attemptCount() <= task.maxRetries()) {
            if (tasks.rescheduleAfterFailure(taskId, fencingToken, safeError, safeTrace,
                    backoff.delayAfter(task.attemptCount())) == 0) {
                throw new StaleFencingTokenException(taskId, fencingToken);
            }
            telemetry.emit(Events.task(TelemetryEventType.TASK_RETRY_SCHEDULED, runs.workflowName(task.workflowRunId()),
                    task, "PENDING", safeError, safeTrace));
            return FailureOutcome.RETRY_SCHEDULED;
        }
        if (tasks.deadLetter(taskId, fencingToken, safeError, safeTrace) == 0) {
            throw new StaleFencingTokenException(taskId, fencingToken);
        }
        telemetry.emit(Events.task(TelemetryEventType.TASK_DEAD_LETTER, runs.workflowName(task.workflowRunId()),
                task, "DEAD_LETTER", safeError, safeTrace));
        lifecycle.onTaskTerminal(task.workflowRunId());
        return FailureOutcome.DEAD_LETTERED;
    }
}
