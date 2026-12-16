package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Spec 2.3, the whole story: a worker stalls mid-step (think: a long GC pause), its lease runs out,
 * the reaper hands the task to another worker, which finishes it. Then the first worker wakes up and
 * reports its own result. The fencing token makes that late result bounce off.
 */
class ZombieWorkerTest extends IntegrationTest {

    @Autowired
    TaskRunner runner;

    @Autowired
    LeaseReaper reaper;

    private final ExecutorService zombieThread = Executors.newSingleThreadExecutor();

    @AfterEach
    void stop() {
        zombieThread.shutdownNow();
    }

    @Test
    void aLateResultFromAStalledWorkerIsDiscarded() throws Exception {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        CountDownLatch zombieWakesUp = new CountDownLatch(1);
        AtomicInteger dispatches = new AtomicInteger();
        fakeDispatcher.respondWith(request -> {
            if (dispatches.incrementAndGet() == 1) {
                awaitLatch(zombieWakesUp); // the stall
                return DispatchResult.succeeded("{\"by\": \"zombie\"}", 1);
            }
            return DispatchResult.succeeded("{\"by\": \"rescuer\"}", 1);
        });

        TaskExecution firstLease = taskRepository.leaseBatch("zombie-worker", 1, 30).getFirst();
        Future<?> zombie = zombieThread.submit(() -> runner.run(firstLease));
        await().atMost(Duration.ofSeconds(5)).until(() -> dispatches.get() == 1);

        fixtures.expireLease(firstLease.id()); // no heartbeats arrived while it stalled
        assertThat(reaper.reap().requeued()).isEqualTo(1);
        fixtures.makeDueNow(firstLease.id());
        TaskExecution secondLease = taskRepository.leaseBatch("rescuer-worker", 1, 30).getFirst();
        runner.run(secondLease);

        zombieWakesUp.countDown();
        zombie.get(5, TimeUnit.SECONDS);

        TaskExecution done = taskRepository.findById(firstLease.id()).orElseThrow();
        assertThat(done.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(done.workerId()).isEqualTo("rescuer-worker");
        assertThat(done.attemptCount()).isEqualTo(2);
        assertThat(done.fencingToken()).isEqualTo(2);
        JSONAssert.assertEquals("{\"by\": \"rescuer\"}", done.outputPayload(), true);
        JSONAssert.assertEquals("{\"step-01\": {\"by\": \"rescuer\"}}", fixtures.sharedContext(runId), true);
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.COMPLETED);
    }
}
