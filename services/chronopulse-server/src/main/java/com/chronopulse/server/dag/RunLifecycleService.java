package com.chronopulse.server.dag;

import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.TaskExecutionRepository.SkippedTask;
import com.chronopulse.server.repository.WorkflowRunRepository;
import com.chronopulse.server.repository.WorkflowRunRepository.FinishedRun;
import com.chronopulse.server.telemetry.Events;
import com.chronopulse.server.telemetry.TelemetryPublisher;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Winds a run down after one of its tasks reached a terminal state (spec gap G1): skips everything
 * downstream of a failure, then finishes the run if nothing can make progress any more.
 *
 * <p>It must run inside the transaction that made the task terminal, and it first locks the run
 * row. That lock is what makes concurrent endings safe: if B is dead-lettered while its sibling C
 * completes, whichever transaction comes second waits for the first to commit and then sees both
 * terminal states, so exactly one of them finishes the run. Without the lock each could see the
 * other as still running, and the run would stay RUNNING forever. {@code RunFinalizationConcurrencyTest}
 * forces that interleaving.
 */
@Service
public class RunLifecycleService {

    private static final Logger log = LoggerFactory.getLogger(RunLifecycleService.class);

    private final TaskExecutionRepository tasks;
    private final WorkflowRunRepository runs;
    private final TelemetryPublisher telemetry;

    public RunLifecycleService(TaskExecutionRepository tasks, WorkflowRunRepository runs, TelemetryPublisher telemetry) {
        this.tasks = tasks;
        this.runs = runs;
        this.telemetry = telemetry;
    }

    /** @return the run's terminal status if this call finished it */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<RunStatus> onTaskTerminal(UUID runId) {
        runs.lockForUpdate(runId);
        List<SkippedTask> skipped = tasks.skipDescendantsOfFailed(runId);
        if (!skipped.isEmpty()) {
            String workflow = runs.workflowName(runId);
            skipped.forEach(task -> telemetry.emit(Events.task(TelemetryEventType.TASK_SKIPPED, workflow, runId,
                    task.id(), task.stepKey(), null, null, null, "SKIPPED", "Skipped: an upstream step failed", null)));
            log.info("Run {}: skipped {} task(s) downstream of a failed step", runId, skipped.size());
        }
        Optional<FinishedRun> finished = runs.finalizeIfDone(runId);
        finished.ifPresent(run -> {
            telemetry.emit(Events.run(run.status() == RunStatus.COMPLETED
                            ? TelemetryEventType.RUN_COMPLETED : TelemetryEventType.RUN_FAILED,
                    runId, run.workflowName(), run.status().name(), run.failureReason()));
            log.info("Run {} finished: {}", runId, run.status());
        });
        return finished.map(FinishedRun::status);
    }
}
