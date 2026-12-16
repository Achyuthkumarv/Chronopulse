package com.chronopulse.starter;

import com.chronopulse.api.TaskDispatchRequest;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * Everything a {@code @ChronoTask} method gets to know about the attempt it is running: which run,
 * which step, the step's input, and the outputs of the steps that completed before it.
 *
 * <p>Created by the starter for each dispatch; user code only reads it.
 */
public final class TaskContext {

    private final TaskDispatchRequest request;
    private final JsonMapper mapper;

    public TaskContext(TaskDispatchRequest request, JsonMapper mapper) {
        this.request = request;
        this.mapper = mapper;
    }

    public UUID workflowRunId() {
        return request.workflowRunId();
    }

    public UUID taskId() {
        return request.taskId();
    }

    public String workflowName() {
        return request.workflowName();
    }

    public String stepKey() {
        return request.stepKey();
    }

    /** Identifies this attempt's lease; useful as part of an idempotency key. */
    public long fencingToken() {
        return request.fencingToken();
    }

    /** Input of this step: the trigger payload for root steps, empty for the others. */
    public Map<String, Object> stepInput() {
        return request.stepInput();
    }

    /** Outputs of every step that has completed in this run, keyed by step key. */
    public Map<String, Object> sharedContext() {
        return request.sharedContext();
    }

    /** The step input converted to {@code type}. */
    public <T> T input(Class<T> type) {
        return mapper.convertValue(request.stepInput(), type);
    }

    /** One upstream step's output as a map, if that step has completed. */
    @SuppressWarnings("unchecked")
    public Optional<Map<String, Object>> upstream(String stepKey) {
        return request.sharedContext().get(stepKey) instanceof Map<?, ?> output
                ? Optional.of((Map<String, Object>) output)
                : Optional.empty();
    }

    /**
     * One upstream step's output converted to {@code type}.
     *
     * @throws IllegalStateException if that step has no output in this run's shared context
     */
    public <T> T upstream(String stepKey, Class<T> type) {
        Map<String, Object> output = upstream(stepKey).orElseThrow(() -> new IllegalStateException(
                "Step '" + stepKey() + "' needs the output of '" + stepKey + "', which is not in the shared context"));
        return mapper.convertValue(output, type);
    }
}
