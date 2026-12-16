package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.server.service.WorkflowRegistrationService;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class TriggerMaterializerTest extends IntegrationTest {

    @Autowired
    TriggerMaterializer materializer;

    @Autowired
    WorkflowRegistrationService registration;

    @Test
    void firesADueDefinitionOnceAndMovesItsNextRunIntoTheFuture() {
        registration.register(Workflows.withCron("ticker", "*/10 * * * * *"));
        makeDue("ticker", Duration.ofSeconds(1));

        assertThat(materializer.tick()).isEqualTo(1);
        assertThat(runCount()).isEqualTo(1);
        assertThat(nextRunAt("ticker")).isAfter(Instant.now());
        assertThat(jdbc.sql("SELECT idempotency_key FROM workflow_runs").query(String.class).single())
                .startsWith("cron:");
        assertThat(jdbc.sql("SELECT count(*) FROM task_executions").query(Integer.class).single()).isEqualTo(4);

        assertThat(materializer.tick()).as("nothing is due any more").isZero();
        assertThat(runCount()).isEqualTo(1);
    }

    @Test
    void aMisfireAfterDowntimeFiresOnceNotOncePerMissedTick() {
        registration.register(Workflows.withCron("ticker", "*/10 * * * * *"));
        makeDue("ticker", Duration.ofHours(2)); // 720 ticks were missed

        assertThat(materializer.tick()).isEqualTo(1);
        assertThat(runCount()).isEqualTo(1);
        assertThat(nextRunAt("ticker")).isBetween(Instant.now(), Instant.now().plusSeconds(11));
    }

    @Test
    void pausedAndTriggerOnlyWorkflowsNeverFire() {
        registration.register(Workflows.withCron("paused", "*/10 * * * * *"));
        makeDue("paused", Duration.ofSeconds(1));
        jdbc.sql("UPDATE workflow_definitions SET is_active = FALSE WHERE workflow_name = 'paused'").update();
        registration.register(Workflows.diamond("manual"));

        assertThat(materializer.tick()).isZero();
        assertThat(runCount()).isZero();
    }

    @Test
    void aBrokenDefinitionDoesNotBlockTheOthers() {
        registration.register(Workflows.withCron("healthy", "*/10 * * * * *"));
        registration.register(Workflows.withCron("corrupt", "*/10 * * * * *"));
        jdbc.sql("UPDATE workflow_definitions SET steps_definition = CAST('{\"not\": \"a list\"}' AS jsonb) "
                + "WHERE workflow_name = 'corrupt'").update();
        makeDue("corrupt", Duration.ofSeconds(2)); // most overdue, so it is attempted first
        makeDue("healthy", Duration.ofSeconds(1));

        assertThat(materializer.tick()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT workflow_name FROM workflow_runs").query(String.class).list())
                .containsExactly("healthy");
        assertThat(nextRunAt("corrupt")).as("rolled back: still due, retried next pass").isBefore(Instant.now());
    }

    private void makeDue(String name, Duration overdueBy) {
        jdbc.sql("UPDATE workflow_definitions SET next_run_at = NOW() - make_interval(secs => :s) "
                        + "WHERE workflow_name = :name AND is_active")
                .param("s", overdueBy.toSeconds())
                .param("name", name)
                .update();
    }

    private Instant nextRunAt(String name) {
        return jdbc.sql("SELECT next_run_at FROM workflow_definitions WHERE workflow_name = :name AND version = 1")
                .param("name", name)
                .query((rs, n) -> rs.getObject(1, java.time.OffsetDateTime.class).toInstant())
                .single();
    }

    private int runCount() {
        return jdbc.sql("SELECT count(*) FROM workflow_runs").query(Integer.class).single();
    }
}
