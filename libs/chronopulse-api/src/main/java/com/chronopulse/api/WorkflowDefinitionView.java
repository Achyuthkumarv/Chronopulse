package com.chronopulse.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The current version of a workflow definition.
 *
 * @param cronExpression the cron that runs: the declared one, or the one set through the API
 * @param declaredCron   the cron the owning service's code sent at its last registration
 * @param cronOverridden true when {@code cronExpression} was set through {@code PATCH /schedule};
 *                       re-registration keeps it until {@code DELETE /schedule/override}
 * @param overlap        what a cron tick does while a run is still going
 */
public record WorkflowDefinitionView(
        UUID id,
        String workflowName,
        int version,
        String ownerService,
        String callbackBaseUrl,
        String cronExpression,
        String declaredCron,
        boolean cronOverridden,
        String timezone,
        int maxRetries,
        boolean active,
        Instant nextRunAt,
        List<StepSpec> steps,
        Instant createdAt,
        Instant updatedAt,
        OverlapPolicy overlap) {
}
