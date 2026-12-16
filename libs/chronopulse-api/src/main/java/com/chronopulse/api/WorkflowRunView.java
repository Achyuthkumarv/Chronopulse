package com.chronopulse.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Full state of one run: its status, the shared context so far, and every task.
 *
 * @param failureReason for FAILED runs, which steps were dead-lettered
 * @param scheduledFor  for a delayed run whose first steps are not due yet, when they will be; else null
 */
public record WorkflowRunView(
        UUID id,
        String workflowName,
        String status,
        String failureReason,
        String idempotencyKey,
        Map<String, Object> sharedContext,
        Instant startedAt,
        Instant finishedAt,
        List<TaskView> tasks,
        Instant scheduledFor) {
}
