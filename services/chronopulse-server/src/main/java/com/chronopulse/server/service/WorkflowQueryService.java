package com.chronopulse.server.service;

import com.chronopulse.api.UpdateScheduleRequest;
import com.chronopulse.api.WorkflowDefinitionView;
import com.chronopulse.server.domain.InvalidWorkflowException;
import com.chronopulse.server.domain.WorkflowDefinition;
import com.chronopulse.server.domain.WorkflowNotFoundException;
import com.chronopulse.server.json.JsonCodec;
import com.chronopulse.server.repository.WorkflowDefinitionRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the current definition of a workflow and changes its schedule in place (no new version).
 */
@Service
public class WorkflowQueryService {

    private static final Logger log = LoggerFactory.getLogger(WorkflowQueryService.class);

    private final WorkflowDefinitionRepository definitions;
    private final ScheduleCalculator schedule;
    private final JsonCodec json;

    public WorkflowQueryService(WorkflowDefinitionRepository definitions, ScheduleCalculator schedule, JsonCodec json) {
        this.definitions = definitions;
        this.schedule = schedule;
        this.json = json;
    }

    /** The current version of every workflow, active or paused, sorted by name. */
    @Transactional(readOnly = true)
    public List<WorkflowDefinitionView> all() {
        return definitions.findAllLatest().stream().map(this::toView).toList();
    }

    @Transactional(readOnly = true)
    public WorkflowDefinitionView current(String workflowName) {
        return toView(definitions.findLatest(workflowName)
                .orElseThrow(() -> new WorkflowNotFoundException(workflowName)));
    }

    /**
     * PATCH semantics: {@code null} keeps a setting, {@code ""} removes the cron. The next fire time
     * is recomputed from now when the cron changes or the workflow is resumed, so a resumed workflow
     * does not immediately fire for the ticks it missed while paused.
     *
     * <p>Setting the cron (even to {@code ""}, or to the declared value) marks it as overridden, so the
     * owning service's next registration keeps it. Only {@link #clearOverride} hands it back.
     */
    @Transactional
    public WorkflowDefinitionView updateSchedule(String workflowName, UpdateScheduleRequest request) {
        // Unknown JSON fields are dropped, so a typo such as "cron" arrives as an empty request.
        if (request.cronExpression() == null && request.isActive() == null) {
            throw new InvalidWorkflowException(List.of(
                    "Nothing to change: send cronExpression (\"\" removes the schedule) and/or isActive"));
        }
        WorkflowDefinition current = lockCurrent(workflowName);

        boolean setsCron = request.cronExpression() != null;
        String cron = !setsCron
                ? current.cronExpression()
                : (request.cronExpression().isBlank() ? null : request.cronExpression().trim());
        boolean overridden = setsCron || current.cronOverridden();
        boolean active = request.isActive() == null ? current.active() : request.isActive();
        schedule.problem(cron, current.timezone()).ifPresent(p -> {
            throw new InvalidWorkflowException(List.of(p));
        });

        return apply(current, cron, overridden, active);
    }

    /**
     * {@code DELETE /schedule/override}: the cron declared in code runs again, from now on rather than
     * at the next restart. A paused workflow stays paused. Without an override this changes nothing.
     */
    @Transactional
    public WorkflowDefinitionView clearOverride(String workflowName) {
        WorkflowDefinition current = lockCurrent(workflowName);
        if (!current.cronOverridden()) {
            return toView(current);
        }
        return apply(current, current.declaredCron(), false, current.active());
    }

    /**
     * The per-name lock serializes this with registrations (which may be inserting a newer version);
     * the row lock then waits for a cron loop that is firing this definition.
     */
    private WorkflowDefinition lockCurrent(String workflowName) {
        definitions.lockWorkflowName(workflowName);
        return definitions.findLatestForUpdate(workflowName)
                .orElseThrow(() -> new WorkflowNotFoundException(workflowName));
    }

    private WorkflowDefinitionView apply(WorkflowDefinition current, String cron, boolean overridden, boolean active) {
        boolean cronChanged = !Objects.equals(cron, current.cronExpression());
        boolean resumed = active && !current.active();
        Instant nextRunAt = current.nextRunAt();
        if (cron == null) {
            nextRunAt = null;
        } else if (cronChanged || resumed || nextRunAt == null) {
            nextRunAt = schedule.next(cron, current.timezone(), Instant.now());
        }

        definitions.updateSchedule(current.id(), cron, overridden, active, nextRunAt);
        log.info("Schedule of {} v{} is now cron={}{} active={} next={}", current.workflowName(), current.version(),
                cron, overridden ? " (set through the API)" : " (declared in code)", active, nextRunAt);
        return toView(definitions.findById(current.id()).orElseThrow());
    }

    private WorkflowDefinitionView toView(WorkflowDefinition d) {
        return new WorkflowDefinitionView(d.id(), d.workflowName(), d.version(), d.ownerService(),
                d.callbackBaseUrl(), d.cronExpression(), d.declaredCron(), d.cronOverridden(), d.timezone(), d.maxRetries(), d.active(),
                d.nextRunAt(), json.readSteps(d.stepsDefinition()), d.createdAt(), d.updatedAt(), d.overlap());
    }
}
