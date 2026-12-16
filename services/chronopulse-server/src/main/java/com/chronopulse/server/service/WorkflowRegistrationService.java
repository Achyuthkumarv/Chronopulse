package com.chronopulse.server.service;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.server.domain.InvalidWorkflowException;
import com.chronopulse.server.domain.NewDefinition;
import com.chronopulse.server.domain.WorkflowDefinition;
import com.chronopulse.server.json.JsonCodec;
import com.chronopulse.server.repository.WorkflowDefinitionRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Registers workflows idempotently (spec 3.5): identical content is a no-op, changed content becomes
 * the next version and retires the previous one (gap G4). Clients can therefore register on every
 * startup without piling up versions.
 *
 * <p>Two settings made through the API survive a new version: a pause, and a cron override
 * (plan/phase-9-schedule-override.md). The code's cron is always recorded as {@code declared_cron}.
 */
@Service
public class WorkflowRegistrationService {

    private static final Logger log = LoggerFactory.getLogger(WorkflowRegistrationService.class);

    private final WorkflowValidator validator;
    private final WorkflowDefinitionRepository definitions;
    private final ScheduleCalculator schedule;
    private final JsonCodec json;

    public WorkflowRegistrationService(WorkflowValidator validator, WorkflowDefinitionRepository definitions,
                                       ScheduleCalculator schedule, JsonCodec json) {
        this.validator = validator;
        this.definitions = definitions;
        this.schedule = schedule;
        this.json = json;
    }

    public record Registration(WorkflowDefinition definition, boolean created) {
    }

    @Transactional
    public Registration register(RegisterWorkflowRequest request) {
        List<String> problems = validator.validate(request);
        if (!problems.isEmpty()) {
            throw new InvalidWorkflowException(problems);
        }

        // Waits for a concurrent registration or schedule change of this workflow to commit, so the
        // read below sees it. Two copies of a service starting together then both succeed.
        definitions.lockWorkflowName(request.workflowName());
        // FOR UPDATE also waits for a cron tick of the current version that is being fired right now,
        // so next_run_at below is read after the materializer has moved it on (B4 in plan/phase-11).
        Optional<WorkflowDefinition> current = definitions.findLatestForUpdate(request.workflowName());
        if (current.isPresent() && sameContent(current.get(), request)) {
            return new Registration(current.get(), false);
        }

        int version = current.map(d -> d.version() + 1).orElse(1);
        // A paused workflow stays paused across re-registration; a new workflow starts active.
        boolean active = current.map(WorkflowDefinition::active).orElse(true);
        // Likewise a cron set through the API stays; the code's cron is recorded but not used.
        boolean overridden = current.map(WorkflowDefinition::cronOverridden).orElse(false);
        String cron = overridden ? current.get().cronExpression() : request.cronExpression();
        if (overridden) {
            warnAboutKeptOverride(current.get(), request);
            // The kept cron is now read in the new version's timezone, which may itself be new.
            schedule.problem(cron, request.timezone()).ifPresent(p -> {
                throw new InvalidWorkflowException(List.of(("the cron set through the API, '%s', does not work "
                        + "with timezone '%s': %s").formatted(cron, request.timezone(), p)));
            });
        }
        Instant nextRunAt = nextRunAt(current, cron, request.timezone());

        UUID id = definitions.insert(new NewDefinition(
                request.workflowName(), version, request.ownerService(), request.callbackBaseUrl(),
                cron, request.cronExpression(), overridden, request.timezone(), json.write(request.steps()),
                request.maxRetries(), active, nextRunAt, request.overlap()));
        definitions.deactivateOthers(request.workflowName(), version);

        log.info("Registered workflow {} v{} ({} steps, cron={}{}, next run {})",
                request.workflowName(), version, request.steps().size(), cron,
                overridden ? " set through the API" : "", nextRunAt);
        return new Registration(definitions.findById(id).orElseThrow(), true);
    }

    /**
     * The new version's first fire time. If the schedule is the same as the current version's, the
     * current version's pending tick is carried over: computing "next after now" instead would drop a
     * tick that is due but has not been fired yet, and a new version registered at the very moment of
     * a tick would lose it. Cron runs are keyed by workflow name, not version, so a tick carried over
     * that the old version did fire is refused by the unique key instead of running twice.
     */
    private Instant nextRunAt(Optional<WorkflowDefinition> current, String cron, String timezone) {
        if (cron == null) {
            return null;
        }
        if (current.isPresent() && current.get().active() && current.get().nextRunAt() != null
                && cron.equals(current.get().cronExpression()) && timezone.equals(current.get().timezone())) {
            return current.get().nextRunAt();
        }
        return schedule.next(cron, timezone, Instant.now());
    }

    private void warnAboutKeptOverride(WorkflowDefinition current, RegisterWorkflowRequest request) {
        if (!Objects.equals(current.declaredCron(), request.cronExpression())) {
            log.warn("Workflow {}: the code now declares cron={} but cron={} set through the API stays in effect; "
                            + "DELETE /api/v1/workflows/{}/schedule/override to use the code's cron",
                    request.workflowName(), request.cronExpression(), current.cronExpression(), request.workflowName());
        }
        if (current.cronExpression() != null && !Objects.equals(current.timezone(), request.timezone())) {
            log.warn("Workflow {}: timezone changes from {} to {}; cron={} set through the API is now read in {}",
                    request.workflowName(), current.timezone(), request.timezone(), current.cronExpression(),
                    request.timezone());
        }
    }

    private boolean sameContent(WorkflowDefinition current, RegisterWorkflowRequest request) {
        return Objects.equals(current.ownerService(), request.ownerService())
                && Objects.equals(current.callbackBaseUrl(), request.callbackBaseUrl())
                // The declared cron, not the running one: a cron set through the API is not a code change.
                && Objects.equals(current.declaredCron(), request.cronExpression())
                && Objects.equals(current.timezone(), request.timezone())
                && current.maxRetries() == request.maxRetries()
                && current.overlap() == request.overlap()
                && json.readSteps(current.stepsDefinition()).equals(request.steps());
    }
}
