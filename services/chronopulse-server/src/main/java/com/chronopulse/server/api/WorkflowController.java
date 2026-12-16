package com.chronopulse.server.api;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.RegisterWorkflowResponse;
import com.chronopulse.api.RunSummaryView;
import com.chronopulse.api.TriggerRunRequest;
import com.chronopulse.api.TriggerRunResponse;
import com.chronopulse.api.UpdateScheduleRequest;
import com.chronopulse.api.WorkflowDefinitionView;
import com.chronopulse.server.domain.WorkflowDefinition;
import com.chronopulse.server.service.RunService;
import com.chronopulse.server.service.WorkflowQueryService;
import com.chronopulse.server.service.WorkflowRegistrationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Control plane API for workflows (spec 3.5). */
@RestController
@RequestMapping("/api/v1/workflows")
public class WorkflowController {

    private final WorkflowRegistrationService registration;
    private final WorkflowQueryService workflows;
    private final RunService runs;

    public WorkflowController(WorkflowRegistrationService registration, WorkflowQueryService workflows,
                              RunService runs) {
        this.registration = registration;
        this.workflows = workflows;
        this.runs = runs;
    }

    /** 201 when a new version was created, 200 when the content matched the current version. */
    @PostMapping("/register")
    public ResponseEntity<RegisterWorkflowResponse> register(@Valid @RequestBody RegisterWorkflowRequest request) {
        WorkflowRegistrationService.Registration result = registration.register(request);
        WorkflowDefinition d = result.definition();
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(new RegisterWorkflowResponse(d.id(), d.workflowName(), d.version(), d.active(),
                        d.cronExpression(), d.cronOverridden(), d.nextRunAt(), result.created()));
    }

    /**
     * 202 with the new run, or 200 with the earlier run when the Idempotency-Key was seen before.
     * The body may set {@code runAt} or {@code delay} for a later start; 422 if both or too far ahead.
     */
    @PostMapping("/{name}/trigger")
    public ResponseEntity<TriggerRunResponse> trigger(
            @PathVariable String name,
            @RequestHeader(name = "Idempotency-Key", required = false) @Size(max = 128) String idempotencyKey,
            @RequestBody(required = false) TriggerRunRequest body) {
        TriggerRunResponse response = runs.trigger(name, idempotencyKey,
                body == null ? new TriggerRunRequest(Map.of()) : body);
        return ResponseEntity.status(response.deduplicated() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/runs/" + response.runId()))
                .body(response);
    }

    @PatchMapping("/{name}/schedule")
    public WorkflowDefinitionView updateSchedule(@PathVariable String name,
                                                 @Valid @RequestBody UpdateScheduleRequest request) {
        return workflows.updateSchedule(name, request);
    }

    /** Hands the schedule back to the cron declared in code; 200 with the definition either way. */
    @DeleteMapping("/{name}/schedule/override")
    public WorkflowDefinitionView clearScheduleOverride(@PathVariable String name) {
        return workflows.clearOverride(name);
    }

    /** The current version of every workflow, for overviews such as the web UI. */
    @GetMapping
    public List<WorkflowDefinitionView> all() {
        return workflows.all();
    }

    @GetMapping("/{name}")
    public WorkflowDefinitionView current(@PathVariable String name) {
        return workflows.current(name);
    }

    @GetMapping("/{name}/runs")
    public List<RunSummaryView> recentRuns(@PathVariable String name,
                                           @RequestParam(defaultValue = "20") @Min(1) @Max(200) int limit) {
        return runs.recentRuns(name, limit);
    }
}
