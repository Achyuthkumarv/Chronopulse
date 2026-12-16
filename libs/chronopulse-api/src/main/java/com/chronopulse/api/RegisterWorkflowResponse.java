package com.chronopulse.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Result of a registration.
 *
 * @param cronExpression the cron that runs, which differs from the submitted one when overridden
 * @param cronOverridden true when the cron was set through {@code PATCH /schedule}; the submitted
 *                       cron is then recorded but not used until the override is deleted
 * @param created        false when the submitted content matched the current version, so nothing changed
 */
public record RegisterWorkflowResponse(
        UUID definitionId,
        String workflowName,
        int version,
        boolean active,
        String cronExpression,
        boolean cronOverridden,
        Instant nextRunAt,
        boolean created) {
}
