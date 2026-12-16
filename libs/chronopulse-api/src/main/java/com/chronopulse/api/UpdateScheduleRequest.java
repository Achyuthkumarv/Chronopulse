package com.chronopulse.api;

import jakarta.validation.constraints.Size;

/**
 * Body of {@code PATCH /api/v1/workflows/{name}/schedule}. A {@code null} field leaves that setting
 * unchanged; an empty {@code cronExpression} removes the schedule (trigger-only from then on).
 *
 * <p>Setting {@code cronExpression} (including {@code ""}) overrides the cron declared in code: the
 * owning service's next registration keeps it. {@code DELETE /api/v1/workflows/{name}/schedule/override}
 * hands the schedule back to the code.
 *
 * @param cronExpression new Spring 6-field cron, {@code ""} to remove, {@code null} to keep
 * @param isActive       false pauses the workflow: no cron runs and no manual triggers
 */
public record UpdateScheduleRequest(@Size(max = 64) String cronExpression, Boolean isActive) {
}
