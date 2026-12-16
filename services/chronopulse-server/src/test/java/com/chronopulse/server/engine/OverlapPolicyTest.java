package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.OverlapPolicy;
import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.TriggerRunRequest;
import com.chronopulse.server.service.RunService;
import com.chronopulse.server.service.WorkflowRegistrationService;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** "Don't start a new run while the last one is still going" (plan/phase-11, 11d). */
class OverlapPolicyTest extends IntegrationTest {

    @Autowired
    TriggerMaterializer materializer;

    @Autowired
    WorkflowRegistrationService registration;

    @Autowired
    RunService runService;

    @Test
    void skipFiresNothingWhileARunIsStillGoingButMovesTheScheduleOn() {
        registration.register(cron("report", OverlapPolicy.SKIP));
        UUID running = runService.trigger("report", null, Map.of()).runId();
        makeDue("report");
        jdbc.sql("DELETE FROM outbox_events").update();

        materializer.tick();

        assertThat(runCount()).as("no second run").isEqualTo(1);
        assertThat(nextRunAt("report")).isAfter(Instant.now());
        assertThat(jdbc.sql("SELECT event_type || ':' || partition_key FROM outbox_events").query(String.class).list())
                .as("the skip is reported on the run that was still going")
                .containsExactly("RUN_SKIPPED:" + running);
    }

    @Test
    void skipFiresAgainOnceTheEarlierRunHasFinished() {
        registration.register(cron("report", OverlapPolicy.SKIP));
        UUID earlier = runService.trigger("report", null, Map.of()).runId();
        runService.cancel(earlier);
        makeDue("report");

        materializer.tick();

        assertThat(runCount()).isEqualTo(2);
    }

    @Test
    void allowStartsANewRunAlongsideTheOldOne() {
        registration.register(cron("report", OverlapPolicy.ALLOW));
        runService.trigger("report", null, Map.of());
        makeDue("report");

        materializer.tick();

        assertThat(runCount()).isEqualTo(2);
    }

    @Test
    void aBookedRunThatHasNotStartedDoesNotBlockTheSchedule() {
        registration.register(cron("report", OverlapPolicy.SKIP));
        runService.trigger("report", null,
                new TriggerRunRequest(Map.of(), null, Duration.ofDays(3)));
        makeDue("report");

        materializer.tick();

        assertThat(runCount()).isEqualTo(2);
    }

    @Test
    void changingTheOverlapPolicyIsANewVersion() {
        assertThat(registration.register(cron("report", OverlapPolicy.ALLOW)).definition().version()).isEqualTo(1);
        assertThat(registration.register(cron("report", OverlapPolicy.ALLOW)).definition().version()).as("same content").isEqualTo(1);
        assertThat(registration.register(cron("report", OverlapPolicy.SKIP)).definition().version()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT overlap_policy FROM workflow_definitions WHERE is_active").query(String.class).single())
                .isEqualTo("SKIP");
    }

    private static RegisterWorkflowRequest cron(String name, OverlapPolicy overlap) {
        RegisterWorkflowRequest d = Workflows.withCron(name, "0 0 * * * *");
        return new RegisterWorkflowRequest(d.workflowName(), d.ownerService(), d.callbackBaseUrl(),
                d.cronExpression(), d.timezone(), d.maxRetries(), d.steps(), overlap);
    }

    private void makeDue(String name) {
        jdbc.sql("UPDATE workflow_definitions SET next_run_at = NOW() - interval '1 second' "
                + "WHERE workflow_name = :name AND is_active").param("name", name).update();
    }

    private int runCount() {
        return jdbc.sql("SELECT count(*) FROM workflow_runs").query(Integer.class).single();
    }

    private Instant nextRunAt(String name) {
        return jdbc.sql("SELECT next_run_at FROM workflow_definitions WHERE workflow_name = :name AND is_active")
                .param("name", name).query(Instant.class).single();
    }
}
