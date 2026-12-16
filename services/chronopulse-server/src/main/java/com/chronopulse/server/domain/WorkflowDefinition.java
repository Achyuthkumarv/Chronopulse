package com.chronopulse.server.domain;

import com.chronopulse.api.OverlapPolicy;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of {@code workflow_definitions}; {@code stepsDefinition} is the raw JSON array of steps.
 *
 * <p>{@code cronExpression} is the cron that runs. {@code declaredCron} is what the owning service's
 * code sent at its last registration. They differ only while {@code cronOverridden} is true, i.e. after
 * the cron was set through {@code PATCH /schedule}; a database constraint enforces that.
 */
public record WorkflowDefinition(
        UUID id,
        String workflowName,
        int version,
        String ownerService,
        String callbackBaseUrl,
        String cronExpression,
        String declaredCron,
        boolean cronOverridden,
        String timezone,
        String stepsDefinition,
        int maxRetries,
        boolean active,
        Instant nextRunAt,
        Instant createdAt,
        Instant updatedAt,
        OverlapPolicy overlap) {
}
