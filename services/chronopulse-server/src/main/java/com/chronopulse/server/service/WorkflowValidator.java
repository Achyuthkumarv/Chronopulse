package com.chronopulse.server.service;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.StepSpec;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Semantic checks on a registration that bean validation cannot express: DAG shape, cron syntax,
 * timezone, and dispatch targets. Field-level rules (blank names, lengths) are the record's
 * annotations and are rejected earlier with 400; everything here is reported together with 422.
 */
@Component
public class WorkflowValidator {

    /**
     * Highest {@code maxRetries} accepted. 20 retries with the default backoff already span well over
     * an hour of waiting; more is almost certainly a mistake, and {@code 2^(attempt-1)} grows past any
     * sensible number long before an int runs out.
     */
    public static final int MAX_RETRIES_LIMIT = 20;

    private final DagValidator dagValidator;
    private final ScheduleCalculator schedule;

    public WorkflowValidator(DagValidator dagValidator, ScheduleCalculator schedule) {
        this.dagValidator = dagValidator;
        this.schedule = schedule;
    }

    public List<String> validate(RegisterWorkflowRequest request) {
        List<String> problems = new ArrayList<>(dagValidator.validate(request.steps()));
        schedule.problem(request.cronExpression(), request.timezone()).ifPresent(problems::add);
        if (request.maxRetries() > MAX_RETRIES_LIMIT) {
            problems.add("maxRetries %d is more than the limit of %d".formatted(request.maxRetries(), MAX_RETRIES_LIMIT));
        }
        for (StepSpec step : request.steps()) {
            if (step.maxRetries() != null && step.maxRetries() > MAX_RETRIES_LIMIT) {
                problems.add("step '%s': maxRetries %d is more than the limit of %d"
                        .formatted(step.stepKey(), step.maxRetries(), MAX_RETRIES_LIMIT));
            }
        }
        if (request.callbackBaseUrl() != null && !Targets.isHttpUrl(request.callbackBaseUrl())) {
            problems.add("callbackBaseUrl '%s' must be an absolute http(s) URL".formatted(request.callbackBaseUrl()));
            return problems; // target checks would only repeat this
        }
        for (StepSpec step : request.steps()) {
            Targets.problem(request.callbackBaseUrl(), step).ifPresent(problems::add);
        }
        return problems;
    }
}
