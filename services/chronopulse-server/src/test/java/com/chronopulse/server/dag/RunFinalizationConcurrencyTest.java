package com.chronopulse.server.dag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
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
 * The run's last two tasks end at the same moment, one dead-lettered and one completed. Exactly one
 * of the two transactions must see both endings and finish the run.
 *
 * <p>Learning exercise: delete the {@code runs.lockForUpdate(runId)} line in
 * {@link RunLifecycleService#onTaskTerminal} and run this again. The completion no longer waits,
 * each transaction sees the other task as still running, and the run stays RUNNING forever.
 */
class RunFinalizationConcurrencyTest extends IntegrationTest {

    @Autowired
    DagProgressionService dag;

    private final ExecutorService threads = Executors.newFixedThreadPool(2);

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    void aDeadLetterRacingASiblingCompletionStillFinishesTheRun() throws Exception {
        Map<String, List<String>> fork = new LinkedHashMap<>();
        fork.put("A", List.of());
        fork.put("B", List.of("A"));
        fork.put("C", List.of("A"));
        UUID runId = fixtures.createRun(fork);
        TaskExecution a = taskRepository.leaseBatch("w", 1, 30).getFirst();
        dag.completeTask(a.id(), a.fencingToken(), "{}");
        fixtures.setMaxRetries(runId, "B", 0);
        Map<String, TaskExecution> leased = taskRepository.leaseBatch("w", 10, 30).stream()
                .collect(Collectors.toMap(TaskExecution::stepKey, Function.identity()));

        CountDownLatch bDeadButNotCommitted = new CountDownLatch(1);
        CountDownLatch commitB = new CountDownLatch(1);
        Future<FailureOutcome> failingB = threads.submit(() -> tx.execute(status -> {
            FailureOutcome outcome = dag.failTask(leased.get("B").id(), leased.get("B").fencingToken(), "boom", null);
            bDeadButNotCommitted.countDown();
            awaitLatch(commitB);
            return outcome;
        }));
        awaitLatch(bDeadButNotCommitted);

        Future<CompletionResult> completingC = threads.submit(
                () -> dag.completeTask(leased.get("C").id(), leased.get("C").fencingToken(), "{}"));
        // Either C is now waiting for B's run-row lock (correct), or it already ran to the end (the bug).
        await().atMost(Duration.ofSeconds(5)).until(() -> completingC.isDone() || sessionsWaitingOnLocks() >= 1);
        commitB.countDown();
        failingB.get(5, TimeUnit.SECONDS);
        completingC.get(5, TimeUnit.SECONDS);

        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.FAILED);
        assertThat(fixtures.run(runId).failureReason()).isEqualTo("Dead-lettered: B");
    }
}
