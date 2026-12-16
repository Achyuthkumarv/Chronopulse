package com.chronopulse.server.dag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Siblings B and C finish at the same moment; their join step D must still be unblocked.
 *
 * <p>The dangerous interleaving: B's transaction has already run its unblock check (C was not done
 * yet) but has not committed when C's transaction runs its own check (B is not visibly done yet).
 * Each sees the other as unfinished and D would stay BLOCKED forever. The run-row lock taken by
 * {@code mergeSharedContext} prevents that: C waits for B's commit before it checks.
 *
 * <p>Learning exercise: swap {@code mergeSharedContext} and {@code unblockDependents} in
 * {@link DagProgressionService#completeTask} and run this test again.
 */
class DagUnblockConcurrencyTest extends IntegrationTest {

    @Autowired
    DagProgressionService dag;

    private final ExecutorService threads = Executors.newFixedThreadPool(2);

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    void theLastSiblingToFinishAlwaysUnblocksTheJoin() throws Exception {
        UUID runId = fixtures.createRun(DagFixtures.diamond());
        TaskExecution a = taskRepository.leaseBatch("w", 10, 30).getFirst();
        dag.completeTask(a.id(), a.fencingToken(), "{}");
        Map<String, TaskExecution> siblings = taskRepository.leaseBatch("w", 10, 30).stream()
                .collect(Collectors.toMap(TaskExecution::stepKey, Function.identity()));
        TaskExecution b = siblings.get("B");
        TaskExecution c = siblings.get("C");

        CountDownLatch bCheckedButNotCommitted = new CountDownLatch(1);
        CountDownLatch commitB = new CountDownLatch(1);

        // B: completes inside an outer transaction (completeTask joins it) and holds it open.
        Future<CompletionResult> completingB = threads.submit(() -> tx.execute(status -> {
            CompletionResult result = dag.completeTask(b.id(), b.fencingToken(), "{\"b\": 1}");
            bCheckedButNotCommitted.countDown();
            awaitLatch(commitB);
            return result;
        }));
        awaitLatch(bCheckedButNotCommitted);

        // C: its own transaction. It must block on the run row until B commits.
        Future<CompletionResult> completingC = threads.submit(() -> dag.completeTask(c.id(), c.fencingToken(), "{\"c\": 2}"));
        await().atMost(Duration.ofSeconds(5)).until(() -> sessionsWaitingOnLocks() >= 1);
        assertThat(completingC.isDone()).as("C waits for B's run-row lock").isFalse();

        commitB.countDown();
        CompletionResult resultB = completingB.get(5, TimeUnit.SECONDS);
        CompletionResult resultC = completingC.get(5, TimeUnit.SECONDS);

        assertThat(resultB.unblockedCount()).as("B checked while C was still running").isZero();
        assertThat(resultC.unblockedCount()).as("C checked after B's commit was visible").isEqualTo(1);
        assertThat(fixtures.statusOf(runId, "D")).isEqualTo(TaskStatus.PENDING);
    }
}
