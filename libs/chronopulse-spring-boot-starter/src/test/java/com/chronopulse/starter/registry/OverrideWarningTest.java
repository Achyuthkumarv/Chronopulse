package com.chronopulse.starter.registry;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.RegisterWorkflowResponse;
import com.chronopulse.api.StepSpec;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** When the server keeps a cron set through its API, the service's own log must say so. */
class OverrideWarningTest {

    @Test
    void warnsWhenTheServerKeepsADifferentCronSetThroughItsApi() {
        assertThat(WorkflowRegistrar.overrideWarning(request(null), response("0 30 2 * * *", true)))
                .hasValue("Workflow demo-etl: the ChronoPulse server keeps cron '0 30 2 * * *', set through its API; "
                        + "@ChronoTask declares no cron. DELETE /api/v1/workflows/demo-etl/schedule/override "
                        + "on the server to use the cron from the code.");
    }

    @Test
    void namesBothCronsAndAnOverrideThatRemovedTheSchedule() {
        assertThat(WorkflowRegistrar.overrideWarning(request("0 0 6 * * *"), response(null, true)))
                .hasValueSatisfying(w -> assertThat(w).contains("keeps no cron").contains("declares cron '0 0 6 * * *'"));
    }

    @Test
    void staysQuietWithoutAnOverride() {
        assertThat(WorkflowRegistrar.overrideWarning(request("0 0 6 * * *"), response("0 0 6 * * *", false))).isEmpty();
    }

    @Test
    void staysQuietWhenTheOverrideEqualsTheCodesCron() {
        assertThat(WorkflowRegistrar.overrideWarning(request("0 0 6 * * *"), response("0 0 6 * * *", true))).isEmpty();
    }

    private static RegisterWorkflowRequest request(String cron) {
        return new RegisterWorkflowRequest("demo-etl", "demo-service", "http://localhost:8081", cron, null, null,
                List.of(StepSpec.http("extract")));
    }

    private static RegisterWorkflowResponse response(String runningCron, boolean overridden) {
        return new RegisterWorkflowResponse(UUID.randomUUID(), "demo-etl", 1, true, runningCron, overridden, null, false);
    }
}
