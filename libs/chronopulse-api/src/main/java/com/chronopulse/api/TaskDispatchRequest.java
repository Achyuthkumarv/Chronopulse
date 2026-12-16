package com.chronopulse.api;

import java.util.Map;
import java.util.UUID;

/**
 * What the server sends to the owning service when it dispatches one task (spec section 3.4).
 *
 * @param workflowRunId the run this task belongs to
 * @param taskId        the task being executed
 * @param workflowName  name of the workflow definition
 * @param stepKey       which step of the workflow to execute
 * @param fencingToken  token of the lease this dispatch was made under; the client echoes it on
 *                      heartbeats and asynchronous callbacks so stale results can be rejected
 * @param stepInput     input for this step (the trigger payload for root steps, empty otherwise)
 * @param sharedContext outputs of the steps that already completed in this run, keyed by step key
 */
public record TaskDispatchRequest(
        UUID workflowRunId,
        UUID taskId,
        String workflowName,
        String stepKey,
        long fencingToken,
        Map<String, Object> stepInput,
        Map<String, Object> sharedContext) {

    public TaskDispatchRequest {
        stepInput = stepInput == null ? Map.of() : stepInput;
        sharedContext = sharedContext == null ? Map.of() : sharedContext;
    }
}
