package com.chronopulse.api;

/**
 * Body of {@code POST /api/v1/tasks/{taskId}/heartbeat}: extends the lease of a task that is still
 * being worked on asynchronously.
 *
 * @param fencingToken the token from the dispatch request; a stale token is rejected with 409
 */
public record TaskHeartbeatRequest(long fencingToken) {
}
