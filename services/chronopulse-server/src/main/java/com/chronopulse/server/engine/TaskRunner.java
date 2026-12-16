package com.chronopulse.server.engine;

import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.server.dag.CompletionResult;
import com.chronopulse.server.dag.DagProgressionService;
import com.chronopulse.server.dag.FailureOutcome;
import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.dispatch.DispatcherRegistry;
import com.chronopulse.server.domain.StaleFencingTokenException;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskNotFoundException;
import com.chronopulse.server.domain.WorkflowRun;
import com.chronopulse.server.json.JsonCodec;
import com.chronopulse.server.metrics.ChronoMetrics;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Executes one leased task on the calling (virtual) thread: build the request, dispatch it, and
 * record the outcome, renewing the lease until the outcome is recorded. Never throws; anything
 * unexpected leaves the task LEASED, and the reaper takes it back once the lease runs out.
 *
 * <p>Recording the outcome is retried a few times when the database fails (B3 in plan/phase-11): the
 * step has already run, so giving up there would turn a success into a retry, or a dead letter on the
 * final attempt. A stale fencing token is never retried: it means another attempt owns the task.
 */
@Component
public class TaskRunner {

    private static final Logger log = LoggerFactory.getLogger(TaskRunner.class);
    /** Pauses before the 2nd, 3rd and 4th try to record an outcome. */
    static final List<Duration> RECORD_RETRY_DELAYS =
            List.of(Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(2));

    private final WorkflowRunRepository runs;
    private final TaskExecutionRepository tasks;
    private final DispatcherRegistry dispatchers;
    private final DagProgressionService dag;
    private final LeaseHeartbeatManager heartbeats;
    private final ChronoMetrics metrics;
    private final JsonCodec json;

    public TaskRunner(WorkflowRunRepository runs, TaskExecutionRepository tasks, DispatcherRegistry dispatchers,
                      DagProgressionService dag, LeaseHeartbeatManager heartbeats, ChronoMetrics metrics,
                      JsonCodec json) {
        this.runs = runs;
        this.tasks = tasks;
        this.dispatchers = dispatchers;
        this.dag = dag;
        this.heartbeats = heartbeats;
        this.metrics = metrics;
        this.json = json;
    }

    public void run(TaskExecution task) {
        MDC.put("runId", task.workflowRunId().toString());
        MDC.put("taskId", task.id().toString());
        MDC.put("stepKey", task.stepKey());
        heartbeats.track(task.id(), task.fencingToken()); // keep the lease alive for as long as the step runs
        try {
            WorkflowRun run = runs.findById(task.workflowRunId()).orElseThrow();
            TaskDispatchRequest request = new TaskDispatchRequest(run.id(), task.id(), run.workflowName(),
                    task.stepKey(), task.fencingToken(), json.readMap(task.inputPayload()),
                    json.readMap(run.sharedContext()));

            log.debug("Dispatching {} attempt {} on {}", task.stepKey(), task.attemptCount(), Thread.currentThread());
            DispatchResult result = dispatchers.forMode(task.executionMode()).dispatch(task, request);
            metrics.dispatched(run.workflowName(), task.stepKey(), result);

            if (result.outcome() == DispatchResult.Outcome.ACCEPTED) {
                // Asynchronous: the command now waits in the topic. Give it the step's timeout to be
                // picked up (B1); from then on the owning service heartbeats and calls back.
                record(() -> tasks.holdForPickup(task.id(), task.fencingToken(), task.timeoutMs()));
                log.info("{}/{} handed off to topic {} on attempt {}; a service must take it within {} ms",
                        run.workflowName(), task.stepKey(), task.targetEndpoint(), task.attemptCount(),
                        task.timeoutMs());
            } else if (result.success()) {
                CompletionResult completion = record(() ->
                        dag.completeTask(task.id(), task.fencingToken(), result.outputJson()));
                metrics.completed(run.workflowName(), task.stepKey());
                log.info("{}/{} completed in {} ms on attempt {} [{}]; unblocked {}", run.workflowName(),
                        task.stepKey(), result.durationMs(), task.attemptCount(), Thread.currentThread(),
                        completion.unblockedCount());
            } else {
                FailureOutcome outcome = record(() -> dag.failTask(task.id(), task.fencingToken(),
                        result.errorMessage(), result.stackTrace()));
                metrics.failed(run.workflowName(), task.stepKey(), outcome);
                log.warn("{}/{} failed on attempt {}/{} after {} ms ({}): {}", run.workflowName(), task.stepKey(),
                        task.attemptCount(), task.maxRetries() + 1, result.durationMs(), outcome, result.errorMessage());
            }
        } catch (StaleFencingTokenException e) {
            metrics.staleResult();
            log.warn("Late result for {} discarded: lease reassigned or run cancelled (fencing token {})",
                    task.stepKey(), task.fencingToken());
        } catch (RuntimeException e) {
            log.error("Unexpected error running {}; it stays LEASED until its lease expires", task.stepKey(), e);
        } finally {
            // Only now: the lease must stay alive while the outcome is being recorded and retried.
            heartbeats.untrack(task.id(), task.fencingToken());
            MDC.clear();
        }
    }

    /** Runs one database write, retrying it after a transient failure. */
    private <T> T record(Supplier<T> write) {
        for (int attempt = 0; ; attempt++) {
            try {
                return write.get();
            } catch (StaleFencingTokenException | TaskNotFoundException e) {
                throw e; // a fact, not a glitch: retrying gives the same answer
            } catch (RuntimeException e) {
                if (attempt >= RECORD_RETRY_DELAYS.size()) {
                    throw e;
                }
                Duration pause = RECORD_RETRY_DELAYS.get(attempt);
                log.warn("Recording the outcome failed ({}); retrying in {} ms", e.getMessage(), pause.toMillis());
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }
}
