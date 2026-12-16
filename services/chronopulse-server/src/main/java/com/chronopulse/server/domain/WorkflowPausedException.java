package com.chronopulse.server.domain;

/** The workflow exists but is paused ({@code is_active = false}), so it accepts no new runs. */
public class WorkflowPausedException extends RuntimeException {

    public WorkflowPausedException(String workflowName) {
        super("Workflow '" + workflowName + "' is paused; set isActive=true to accept runs again");
    }
}
