package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;

class LeaseHeartbeatManagerTest extends IntegrationTest {

    @Autowired
    LeaseHeartbeatManager heartbeats;

    @Autowired
    LeaseReaper reaper;

    @Autowired
    TaskRunner runner;

    @Autowired
    ConfigurableApplicationContext context;

    @Test
    void aStartedManagerRenewsOnItsOwnTimerUntilClosed() {
        fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        jdbc.sql("UPDATE task_executions SET lease_expires_at = NOW() + INTERVAL '2 seconds'").update();
        LeaseHeartbeatManager own = new LeaseHeartbeatManager(taskRepository, 30);
        own.track(leased.id(), leased.fencingToken());
        try {
            own.start(Duration.ofMillis(50));
            await().atMost(Duration.ofSeconds(5)).until(() -> taskRepository.findById(leased.id()).orElseThrow()
                    .leaseExpiresAt().isAfter(Instant.now().plusSeconds(20)));
        } finally {
            own.close();
        }
        jdbc.sql("UPDATE task_executions SET lease_expires_at = NOW() + INTERVAL '2 seconds'").update();
        sleep(200);
        assertThat(taskRepository.findById(leased.id()).orElseThrow().leaseExpiresAt())
                .as("closed: no more renewals").isBefore(Instant.now().plusSeconds(3));
    }

    @Test
    void theWorkerPollerIsDestroyedBeforeTheHeartbeatSoDrainingTasksKeepTheirLeases() {
        // Spring destroys a bean's dependents before the bean. The poller drains in close(), so the
        // heartbeat must be one of its (transitive) dependencies: poller -> task runner -> heartbeat.
        var beans = context.getBeanFactory();
        assertThat(beans.getDependenciesForBean("workerPoller")).contains("taskRunner");
        assertThat(beans.getDependenciesForBean("taskRunner")).contains("leaseHeartbeatManager");
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private final ExecutorService workerThread = Executors.newSingleThreadExecutor();

    @AfterEach
    void stop() {
        workerThread.shutdownNow();
    }

    @Test
    void aBeatPushesTrackedLeasesOut() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        jdbc.sql("UPDATE task_executions SET lease_expires_at = NOW() + INTERVAL '2 seconds'").update();
        heartbeats.track(leased.id(), leased.fencingToken());

        assertThat(heartbeats.beat()).isEqualTo(1);

        assertThat(taskRepository.findById(leased.id()).orElseThrow().leaseExpiresAt())
                .isAfter(Instant.now().plusSeconds(25));
        heartbeats.untrack(leased.id(), leased.fencingToken());
    }

    @Test
    void anOldAttemptFinishingDoesNotStopTheNewAttemptsHeartbeats() {
        UUID taskId = UUID.randomUUID();
        heartbeats.track(taskId, 1);  // the attempt that stalled
        heartbeats.track(taskId, 2);  // the same task, re-leased here after the reaper took it back

        heartbeats.untrack(taskId, 1); // the stalled attempt finally returns

        assertThat(heartbeats.trackedCount()).isEqualTo(1);
        heartbeats.untrack(taskId, 2);
        assertThat(heartbeats.trackedCount()).isZero();
    }

    @Test
    void aReclaimedLeaseIsDroppedNotRenewed() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        heartbeats.track(leased.id(), leased.fencingToken());
        // Someone else holds the task now: requeued and leased again under a newer token.
        fixtures.expireLease(leased.id());
        reaper.reap();
        fixtures.makeDueNow(leased.id());
        taskRepository.leaseBatch("other-worker", 1, 30);

        assertThat(heartbeats.beat()).isZero();
        assertThat(heartbeats.trackedCount()).isZero();
        assertThat(taskRepository.findById(leased.id()).orElseThrow().workerId()).isEqualTo("other-worker");
    }

    /** A step that outlives its lease survives as long as the heartbeats keep coming. */
    @Test
    void heartbeatsKeepTheReaperAwayFromALongRunningStep() throws Exception {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        CountDownLatch stepFinishes = new CountDownLatch(1);
        fakeDispatcher.respondWith(request -> {
            awaitLatch(stepFinishes);
            return DispatchResult.succeeded("{}", 1);
        });
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        Future<?> running = workerThread.submit(() -> runner.run(leased));
        await().atMost(Duration.ofSeconds(5)).until(() -> heartbeats.trackedCount() == 1);

        for (int i = 0; i < 3; i++) { // three lease periods go by...
            jdbc.sql("UPDATE task_executions SET lease_expires_at = NOW() + INTERVAL '1 second'").update();
            assertThat(heartbeats.beat()).isEqualTo(1); // ...but a heartbeat lands in each
            assertThat(reaper.reap()).isEqualTo(new LeaseReaper.ReapResult(0, 0));
        }
        stepFinishes.countDown();
        running.get(5, TimeUnit.SECONDS);

        TaskExecution done = taskRepository.findById(leased.id()).orElseThrow();
        assertThat(done.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(done.attemptCount()).isEqualTo(1);
        assertThat(heartbeats.trackedCount()).isZero();
    }
}
