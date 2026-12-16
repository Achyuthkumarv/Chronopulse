package com.chronopulse.server.support;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.StepSpec;
import java.util.List;

/** Registration requests used across API tests. */
public final class Workflows {

    private Workflows() {
    }

    /** extract -> (left, right) -> join, trigger-only. */
    public static RegisterWorkflowRequest diamond(String name) {
        return new RegisterWorkflowRequest(name, "demo-service", "http://localhost:8081", null, null, null, List.of(
                StepSpec.http("extract"),
                StepSpec.http("left", "extract"),
                StepSpec.http("right", "extract"),
                StepSpec.http("join", "left", "right")));
    }

    public static RegisterWorkflowRequest withCron(String name, String cron) {
        RegisterWorkflowRequest d = diamond(name);
        return new RegisterWorkflowRequest(d.workflowName(), d.ownerService(), d.callbackBaseUrl(), cron,
                d.timezone(), d.maxRetries(), d.steps());
    }

    public static RegisterWorkflowRequest withSteps(String name, List<StepSpec> steps) {
        return new RegisterWorkflowRequest(name, "demo-service", "http://localhost:8081", null, null, null, steps);
    }
}
