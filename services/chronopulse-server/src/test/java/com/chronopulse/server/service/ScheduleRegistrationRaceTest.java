package com.chronopulse.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.api.StepSpec;
import com.chronopulse.api.UpdateScheduleRequest;
import com.chronopulse.api.WorkflowDefinitionView;
import com.chronopulse.server.engine.TriggerMaterializer;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A registration and a schedule change for the same workflow arrive at the same moment, e.g. an
 * operator pauses a workflow while its service is being deployed. Whichever goes first, the result
 * must contain both changes.
 *
 * <p>Row locks cannot guarantee that: a waiting {@code ... ORDER BY version DESC LIMIT 1 FOR UPDATE}
 * re-checks the row it already found and never sees a version inserted meanwhile, so it ends up
 * changing a retired version. The per-name advisory lock taken by
 * {@link com.chronopulse.server.repository.WorkflowDefinitionRepository#lockWorkflowName} makes the
 * second writer wait and then read the newest version.
 *
 * <p>Each test holds the first writer's transaction open, starts the second writer, waits until it
 * is blocked (or already done, which is the bug), then commits the first.
 */
class ScheduleRegistrationRaceTest extends IntegrationTest {

    @Autowired
    WorkflowRegistrationService registration;

    @Autowired
    WorkflowQueryService workflows;

    @Autowired
    TriggerMaterializer materializer;

    private final ExecutorService threads = Executors.newFixedThreadPool(2);

    @BeforeEach
    void registerVersionOne() {
        registration.register(Workflows.diamond("etl"));
    }

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    void aPauseSentWhileANewVersionIsBeingRegisteredLandsOnTheNewVersion() throws Exception {
        WorkflowDefinitionView paused = whileHeldOpen(
                () -> registration.register(changedSteps()),
                () -> workflows.updateSchedule("etl", new UpdateScheduleRequest(null, false)));

        assertThat(paused.version()).as("the PATCH must act on the version that is now current").isEqualTo(2);
        assertThat(latest()).containsEntry("version", 2).containsEntry("is_active", false);
    }

    @Test
    void aNewVersionRegisteredWhileAPauseIsInFlightStaysPaused() throws Exception {
        whileHeldOpen(
                () -> workflows.updateSchedule("etl", new UpdateScheduleRequest(null, false)),
                () -> registration.register(changedSteps()));

        assertThat(latest()).containsEntry("version", 2).containsEntry("is_active", false);
    }

    @Test
    void aCronSetWhileANewVersionIsBeingRegisteredIsKept() throws Exception {
        whileHeldOpen(
                () -> workflows.updateSchedule("etl", new UpdateScheduleRequest("0 30 2 * * *", null)),
                () -> registration.register(changedSteps()));

        assertThat(latest()).containsEntry("version", 2).containsEntry("cron_expression", "0 30 2 * * *");
    }

    @Test
    void twoCopiesOfAServiceRegisteringAtOnceBothSucceed() throws Exception {
        jdbc.sql("TRUNCATE workflow_definitions CASCADE").update();

        WorkflowRegistrationService.Registration second = whileHeldOpen(
                () -> registration.register(Workflows.diamond("etl")),
                () -> registration.register(Workflows.diamond("etl")));

        assertThat(second.created()).as("the second copy sees the first one's version").isFalse();
        assertThat(second.definition().version()).isEqualTo(1);
    }

    // B4 in plan/phase-11: a new version registered at the moment of a cron tick.

    @Test
    void aTickThatIsDueButNotYetFiredIsCarriedOverToTheNewVersion() {
        Instant tick = cronDueOneSecondAgo();

        registration.register(changedStepsWithCron());

        assertThat(latest()).containsEntry("version", 2);
        assertThat(nextRunAtOfLatest()).as("not 'next after now', which would drop the tick").isEqualTo(tick);
        assertThat(materializer.tick()).isEqualTo(1);
        assertThat(cronRunKeys()).containsExactly("cron:etl:" + tick);
    }

    @Test
    void aTickFiredWhileTheNewVersionRegistersRunsOnce() throws Exception {
        Instant tick = cronDueOneSecondAgo();

        whileHeldOpen(() -> materializer.tick(), () -> registration.register(changedStepsWithCron()));

        assertThat(nextRunAtOfLatest()).as("copied after the tick moved it on").isAfter(Instant.now());
        assertThat(materializer.tick()).isZero();
        assertThat(cronRunKeys()).containsExactly("cron:etl:" + tick);
    }

    @Test
    void aTickDueWhileTheNewVersionRegistersFiresOnceUnderTheNewVersion() throws Exception {
        Instant tick = cronDueOneSecondAgo();

        whileHeldOpen(() -> registration.register(changedStepsWithCron()), () -> materializer.tick());
        materializer.tick();

        assertThat(cronRunKeys()).containsExactly("cron:etl:" + tick);
        assertThat(jdbc.sql("""
                        SELECT d.version FROM workflow_runs r JOIN workflow_definitions d ON d.id = r.definition_id
                        """).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void theSameTickCannotRunTwiceEvenAcrossVersions() {
        Instant tick = cronDueOneSecondAgo();
        materializer.tick(); // v1 fires the tick
        registration.register(changedStepsWithCron());
        jdbc.sql("UPDATE workflow_definitions SET next_run_at = :t WHERE version = 2")
                .param("t", java.sql.Timestamp.from(tick)).update(); // as if v2 had been given the same tick

        materializer.tick();

        assertThat(cronRunKeys()).containsExactly("cron:etl:" + tick);
    }

    private Instant cronDueOneSecondAgo() {
        jdbc.sql("TRUNCATE workflow_definitions CASCADE").update();
        registration.register(Workflows.withCron("etl", "0 0 * * * *"));
        Instant tick = Instant.now().minusSeconds(1).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        jdbc.sql("UPDATE workflow_definitions SET next_run_at = :t").param("t", java.sql.Timestamp.from(tick)).update();
        return tick;
    }

    private static com.chronopulse.api.RegisterWorkflowRequest changedStepsWithCron() {
        com.chronopulse.api.RegisterWorkflowRequest r = changedSteps();
        return new com.chronopulse.api.RegisterWorkflowRequest(r.workflowName(), r.ownerService(), r.callbackBaseUrl(),
                "0 0 * * * *", r.timezone(), r.maxRetries(), r.steps());
    }

    private Instant nextRunAtOfLatest() {
        return jdbc.sql("SELECT next_run_at FROM workflow_definitions ORDER BY version DESC LIMIT 1")
                .query(java.sql.Timestamp.class).single().toInstant();
    }

    private List<String> cronRunKeys() {
        return jdbc.sql("SELECT idempotency_key FROM workflow_runs ORDER BY started_at").query(String.class).list();
    }

    /** Runs {@code first} in a transaction that stays open until {@code second} is blocked or done. */
    private <T> T whileHeldOpen(Runnable first, Callable<T> second) throws Exception {
        CountDownLatch firstWritten = new CountDownLatch(1);
        CountDownLatch commitFirst = new CountDownLatch(1);
        Future<?> firstTx = threads.submit(() -> tx.execute(status -> {
            first.run();
            firstWritten.countDown();
            awaitLatch(commitFirst);
            return null;
        }));
        awaitLatch(firstWritten);

        Future<T> secondTx = threads.submit(second);
        await().atMost(Duration.ofSeconds(5)).until(() -> secondTx.isDone() || sessionsWaitingOnLocks() >= 1);
        commitFirst.countDown();
        firstTx.get(5, TimeUnit.SECONDS);
        return secondTx.get(5, TimeUnit.SECONDS);
    }

    private static com.chronopulse.api.RegisterWorkflowRequest changedSteps() {
        return Workflows.withSteps("etl", List.of(StepSpec.http("extract"), StepSpec.http("load", "extract")));
    }

    private Map<String, Object> latest() {
        return jdbc.sql("""
                        SELECT version, is_active, cron_expression FROM workflow_definitions
                        WHERE workflow_name = 'etl' ORDER BY version DESC LIMIT 1
                        """)
                .query().singleRow();
    }
}
