package com.chronopulse.server.domain;

/** No workflow with the given name has ever been registered. */
public class WorkflowNotFoundException extends RuntimeException {

    public WorkflowNotFoundException(String workflowName) {
        super("Workflow '" + workflowName + "' is not registered");
    }
}
