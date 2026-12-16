package com.chronopulse.server.domain;

import com.chronopulse.api.OverlapPolicy;
import java.time.Instant;

/** The values needed to insert one version of a workflow definition. */
public record NewDefinition(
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
        OverlapPolicy overlap) {
}
