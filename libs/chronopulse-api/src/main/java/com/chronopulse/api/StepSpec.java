package com.chronopulse.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * One node of a workflow DAG, as a client registers it.
 *
 * <p>Optional fields are normalised in the compact constructor, so every instance that exists is
 * complete: callers never have to null-check {@code dependsOn}, {@code executionMode} or
 * {@code timeoutMs}. Numeric fields are boxed on purpose: a JSON document that omits them must
 * produce the default, not a silent {@code 0}.
 *
 * <p>The record deliberately has no extra getter-like methods: anything named {@code isX()} or
 * {@code getX()} would be serialized as an extra JSON property and break the round trip.
 *
 * @param stepKey        unique within the workflow, for example {@code "extract"}
 * @param dependsOn      step keys that must be COMPLETED before this one may run; empty for root steps
 * @param executionMode  how the server dispatches this step; defaults to {@link ExecutionMode#HTTP_CALLBACK}
 * @param targetEndpoint for HTTP, an absolute URL or a path appended to the workflow's callback base URL
 *                       (defaults to {@value #DEFAULT_TARGET_ENDPOINT}); for Kafka, the command topic
 * @param maxRetries     retries after the first attempt, so 3 means up to four attempts;
 *                       {@code null} inherits the workflow's value
 * @param timeoutMs      per-attempt dispatch timeout; defaults to {@value #DEFAULT_TIMEOUT_MS}
 */
public record StepSpec(
        @NotBlank @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9_.-]+",
                message = "may contain only letters, digits, '_', '.' and '-'") String stepKey,
        List<String> dependsOn,
        ExecutionMode executionMode,
        @Size(max = 256) String targetEndpoint,
        @PositiveOrZero Integer maxRetries,
        @Positive Integer timeoutMs) {

    public static final String DEFAULT_TARGET_ENDPOINT = "/chronopulse/execute";
    public static final int DEFAULT_TIMEOUT_MS = 30_000;

    public StepSpec {
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        executionMode = executionMode == null ? ExecutionMode.HTTP_CALLBACK : executionMode;
        if ((targetEndpoint == null || targetEndpoint.isBlank()) && executionMode == ExecutionMode.HTTP_CALLBACK) {
            targetEndpoint = DEFAULT_TARGET_ENDPOINT;
        }
        timeoutMs = timeoutMs == null ? DEFAULT_TIMEOUT_MS : timeoutMs;
    }

    /** An HTTP step with every default, for tests and samples. */
    public static StepSpec http(String stepKey, String... dependsOn) {
        return new StepSpec(stepKey, List.of(dependsOn), ExecutionMode.HTTP_CALLBACK, null, null, null);
    }
}
