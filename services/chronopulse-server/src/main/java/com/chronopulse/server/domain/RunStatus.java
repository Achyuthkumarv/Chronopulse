package com.chronopulse.server.domain;

/**
 * Lifecycle of one workflow run: RUNNING until every task is terminal, then COMPLETED or FAILED.
 * CANCELLED when an operator stopped it (POST /api/v1/runs/{id}/cancel). A delayed run is RUNNING
 * from the moment it is created; its first steps are simply not due yet.
 */
public enum RunStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
}
