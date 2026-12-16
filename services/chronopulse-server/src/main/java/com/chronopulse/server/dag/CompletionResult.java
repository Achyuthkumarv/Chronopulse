package com.chronopulse.server.dag;

import java.util.UUID;

/** Outcome of completing one task: which run moved and how many downstream tasks became runnable. */
public record CompletionResult(UUID taskId, UUID workflowRunId, int unblockedCount) {
}
