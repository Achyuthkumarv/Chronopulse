package com.chronopulse.server.engine;

import com.chronopulse.api.StepSpec;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.domain.NewRun;
import com.chronopulse.server.domain.NewTask;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.domain.WorkflowDefinition;
import com.chronopulse.server.domain.WorkflowRun;
import com.chronopulse.server.json.JsonCodec;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import com.chronopulse.server.service.Targets;
import com.chronopulse.server.telemetry.Events;
import com.chronopulse.server.telemetry.TelemetryPublisher;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns a definition into a run: one {@code workflow_runs} row plus one {@code task_executions} row per
 * step, roots PENDING and everything else BLOCKED (spec 2.2 step 2). All rows appear together or not
 * at all, because this joins the caller's transaction.
 */
@Component
public class RunMaterializer {

    private static final Logger log = LoggerFactory.getLogger(RunMaterializer.class);

    private final WorkflowRunRepository runs;
    private final TaskExecutionRepository tasks;
    private final JsonCodec json;
    private final TelemetryPublisher telemetry;

    public RunMaterializer(WorkflowRunRepository runs, TaskExecutionRepository tasks, JsonCodec json,
                           TelemetryPublisher telemetry) {
        this.runs = runs;
        this.tasks = tasks;
        this.json = json;
        this.telemetry = telemetry;
    }

    /** A run that starts now. */
    @Transactional
    public MaterializedRun materialize(WorkflowDefinition definition, String idempotencyKey, String inputJson) {
        return materialize(definition, idempotencyKey, inputJson, null);
    }

    /**
     * @param idempotencyKey optional; a key that was used before returns that run instead
     * @param inputJson      input for the root steps
     * @param startsAt       when the root steps become due, for a delayed run; null means now. The
     *                       worker poller only leases tasks whose {@code scheduled_at} has passed, so
     *                       a delayed run needs nothing else from the engine.
     */
    @Transactional
    public MaterializedRun materialize(WorkflowDefinition definition, String idempotencyKey, String inputJson,
                                       Instant startsAt) {
        Optional<UUID> inserted = runs.insertIfAbsent(
                new NewRun(definition.id(), definition.workflowName(), idempotencyKey, startsAt));
        if (inserted.isEmpty()) {
            WorkflowRun existing = runs.findByIdempotencyKey(idempotencyKey).orElseThrow();
            return new MaterializedRun(existing.id(), existing.workflowName(), existing.status().name(), false,
                    existing.startedAt());
        }

        UUID runId = inserted.get();
        List<StepSpec> steps = json.readSteps(definition.stepsDefinition());
        for (StepSpec step : steps) {
            boolean root = step.dependsOn().isEmpty();
            tasks.insert(new NewTask(
                    runId,
                    step.stepKey(),
                    step.executionMode(),
                    Targets.resolve(definition.callbackBaseUrl(), step),
                    step.dependsOn(),
                    root ? inputJson : "{}",
                    root ? TaskStatus.PENDING : TaskStatus.BLOCKED,
                    step.maxRetries() != null ? step.maxRetries() : definition.maxRetries(),
                    step.timeoutMs(),
                    root ? startsAt : null));
        }
        telemetry.emit(Events.run(TelemetryEventType.RUN_STARTED, runId, definition.workflowName(), "RUNNING", null));
        log.info("Materialized run {} of {} v{} with {} tasks{}", runId, definition.workflowName(),
                definition.version(), steps.size(), startsAt == null ? "" : ", starting at " + startsAt);
        return new MaterializedRun(runId, definition.workflowName(), "RUNNING", true,
                startsAt == null ? Instant.now() : startsAt);
    }
}
