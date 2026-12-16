package com.chronopulse.server.engine;

import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import com.chronopulse.server.telemetry.Events;
import com.chronopulse.server.telemetry.TelemetryPublisher;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Leases a batch of tasks and records a TASK_LEASED event for each, atomically. */
@Service
public class LeaseService {

    private final TaskExecutionRepository tasks;
    private final WorkflowRunRepository runs;
    private final TelemetryPublisher telemetry;

    public LeaseService(TaskExecutionRepository tasks, WorkflowRunRepository runs, TelemetryPublisher telemetry) {
        this.tasks = tasks;
        this.runs = runs;
        this.telemetry = telemetry;
    }

    @Transactional
    public List<TaskExecution> lease(String workerId, int limit, int leaseSeconds) {
        List<TaskExecution> leased = tasks.leaseBatch(workerId, limit, leaseSeconds);
        if (!leased.isEmpty()) {
            Map<java.util.UUID, String> names = runs.workflowNames(leased.stream().map(TaskExecution::workflowRunId).toList());
            leased.forEach(task -> telemetry.emit(Events.task(TelemetryEventType.TASK_LEASED,
                    names.get(task.workflowRunId()), task, "LEASED", null, null)));
        }
        return leased;
    }
}
