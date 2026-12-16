package com.chronopulse.server.api;

import com.chronopulse.api.WorkflowRunView;
import com.chronopulse.server.service.RunService;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Runs by id: reading one, and cancelling one (plan/phase-11, 11d). */
@RestController
public class RunQueryController {

    private final RunService runs;

    public RunQueryController(RunService runs) {
        this.runs = runs;
    }

    @GetMapping("/api/v1/runs/{runId}")
    public WorkflowRunView run(@PathVariable UUID runId) {
        return runs.run(runId);
    }

    /** Cancels a RUNNING run and returns it; 409 if it has already finished, 404 if it does not exist. */
    @PostMapping("/api/v1/runs/{runId}/cancel")
    public WorkflowRunView cancel(@PathVariable UUID runId) {
        return runs.cancel(runId);
    }
}
