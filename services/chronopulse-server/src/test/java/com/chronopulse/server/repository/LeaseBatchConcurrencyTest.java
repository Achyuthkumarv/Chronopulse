package com.chronopulse.server.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The property the whole engine rests on: two workers polling at the same moment get different
 * tasks, and neither waits for the other.
 *
 * <p>Each worker runs in its own thread and its own transaction. Worker A claims a batch and then
 * keeps its transaction open (so its row locks stay held) while worker B polls.
 */
class LeaseBatchConcurrencyTest extends IntegrationTest {

    private final ExecutorService workers = Executors.newFixedThreadPool(2);

    @AfterEach
    void stopWorkers() {
        workers.shutdownNow();
    }

    @Test
    void skipLockedGivesConcurrentWorkersDisjointBatchesWithoutWaiting() throws Exception {
        fixtures.createRun(DagFixtures.independentRoots(10));
        CountDownLatch aHoldsItsLocks = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);

        Future<List<TaskExecution>> workerA = workers.submit(() -> tx.execute(status -> {
            List<TaskExecution> leased = taskRepository.leaseBatch("worker-a", 5, 30);
            aHoldsItsLocks.countDown();
            awaitLatch(releaseA); // transaction stays open, row locks stay held
            return leased;
        }));
        awaitLatch(aHoldsItsLocks);

        long start = System.nanoTime();
        List<TaskExecution> leasedByB = workers
                .submit(() -> tx.execute(status -> taskRepository.leaseBatch("worker-b", 5, 30)))
                .get(5, TimeUnit.SECONDS);
        Duration bTook = Duration.ofNanos(System.nanoTime() - start);

        releaseA.countDown();
        List<TaskExecution> leasedByA = workerA.get(5, TimeUnit.SECONDS);

        assertThat(bTook).as("B must not wait for A's open transaction").isLessThan(Duration.ofSeconds(1));
        assertThat(ids(leasedByA)).hasSize(5).doesNotContainAnyElementsOf(ids(leasedByB));
        assertThat(ids(leasedByB)).hasSize(5);
        assertThat(jdbc.sql("SELECT worker_id, count(*) FROM task_executions WHERE status = 'LEASED' GROUP BY 1")
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getInt(2))).list())
                .containsExactlyInAnyOrder(Map.entry("worker-a", 5), Map.entry("worker-b", 5));
    }

    /**
     * The contrast: the same query without SKIP LOCKED. Worker B blocks on A's locked rows until A
     * commits, and then gets the very rows A was holding. Every extra worker would join that queue.
     */
    @Test
    void plainForUpdateMakesTheSecondWorkerQueueBehindTheFirst() throws Exception {
        fixtures.createRun(DagFixtures.independentRoots(10));
        String lockFive = """
                SELECT id FROM task_executions
                WHERE status = 'PENDING'
                ORDER BY scheduled_at, step_key
                LIMIT 5
                FOR UPDATE
                """;
        CountDownLatch aHoldsItsLocks = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);

        Future<List<UUID>> workerA = workers.submit(() -> tx.execute(status -> {
            List<UUID> locked = jdbc.sql(lockFive).query(UUID.class).list();
            aHoldsItsLocks.countDown();
            awaitLatch(releaseA);
            return locked;
        }));
        awaitLatch(aHoldsItsLocks);

        Future<List<UUID>> workerB = workers.submit(() -> tx.execute(status -> jdbc.sql(lockFive).query(UUID.class).list()));

        await().atMost(Duration.ofSeconds(5)).until(() -> sessionsWaitingOnLocks() >= 1);
        assertThat(workerB.isDone()).as("B is stuck behind A's row locks").isFalse();

        releaseA.countDown();
        assertThat(workerB.get(5, TimeUnit.SECONDS))
                .as("after waiting, B locks exactly the rows A had")
                .containsExactlyInAnyOrderElementsOf(workerA.get(5, TimeUnit.SECONDS));
    }

    private static List<UUID> ids(List<TaskExecution> tasks) {
        return tasks.stream().map(TaskExecution::id).toList();
    }
}
