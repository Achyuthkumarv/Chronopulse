package com.chronopulse.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Body of {@code POST /api/v1/workflows/register}. Registering the same content twice is a no-op;
 * registering changed content creates the next version and retires the previous one.
 *
 * @param workflowName    lower-case kebab-case name, unique per workflow
 * @param ownerService    the service that owns and executes the steps
 * @param callbackBaseUrl base URL that relative step endpoints are appended to, e.g. {@code http://billing:8081}
 * @param cronExpression  Spring 6-field cron (seconds first); {@code null} for trigger-only workflows
 * @param timezone        zone the cron is evaluated in; defaults to UTC
 * @param maxRetries      default retries for steps that do not set their own; defaults to 3
 * @param steps           the DAG
 * @param overlap         what a cron tick does while a run is still going; defaults to ALLOW
 */
public record RegisterWorkflowRequest(
        @NotBlank @Size(max = 128) @Pattern(regexp = "[a-z0-9][a-z0-9-]*",
                message = "must be lower-case kebab-case, e.g. daily-settlement") String workflowName,
        @NotBlank @Size(max = 128) String ownerService,
        @Size(max = 256) String callbackBaseUrl,
        @Size(max = 64) String cronExpression,
        @Size(max = 64) String timezone,
        @PositiveOrZero Integer maxRetries,
        @NotEmpty List<@Valid StepSpec> steps,
        OverlapPolicy overlap) {

    public static final String DEFAULT_TIMEZONE = "UTC";
    public static final int DEFAULT_MAX_RETRIES = 3;

    public RegisterWorkflowRequest {
        cronExpression = (cronExpression == null || cronExpression.isBlank()) ? null : cronExpression.trim();
        timezone = (timezone == null || timezone.isBlank()) ? DEFAULT_TIMEZONE : timezone.trim();
        maxRetries = maxRetries == null ? DEFAULT_MAX_RETRIES : maxRetries;
        steps = steps == null ? List.of() : List.copyOf(steps);
        overlap = overlap == null ? OverlapPolicy.ALLOW : overlap;
    }

    /** Without an overlap policy: ALLOW. */
    public RegisterWorkflowRequest(String workflowName, String ownerService, String callbackBaseUrl,
                                   String cronExpression, String timezone, Integer maxRetries, List<StepSpec> steps) {
        this(workflowName, ownerService, callbackBaseUrl, cronExpression, timezone, maxRetries, steps, null);
    }
}
