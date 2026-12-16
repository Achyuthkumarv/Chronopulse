package com.chronopulse.server.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Single-worker behaviour of the lease query (spec 3.3 A). */
class LeaseBatchTest extends IntegrationTest {

    @Test
    void leasesAtMostLimitOldestFirst() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(3));
        fixtures.scheduleIn(fixtures.task(runId, "step-01").id(), -30);
        fixtures.scheduleIn(fixtures.task(runId, "step-02").id(), -20);
        fixtures.scheduleIn(fixtures.task(runId, "step-03").id(), -10);

        List<TaskExecution> leased = taskRepository.leaseBatch("worker-1", 2, 30);

        assertThat(leased).extracting(TaskExecution::stepKey).containsExactlyInAnyOrder("step-01", "step-02");
        assertThat(fixtures.statusOf(runId, "step-03")).isEqualTo(TaskStatus.PENDING);
    }

    @Test
    void stampsTheLeaseOntoEveryClaimedRow() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        Instant before = Instant.now();

        TaskExecution task = taskRepository.leaseBatch("worker-1", 10, 30).getFirst();

        assertThat(task.status()).isEqualTo(TaskStatus.LEASED);
        assertThat(task.workerId()).isEqualTo("worker-1");
        assertThat(task.attemptCount()).isEqualTo(1);
        assertThat(task.fencingToken()).isEqualTo(1);
        assertThat(task.startedAt()).isCloseTo(before, within(2, ChronoUnit.SECONDS));
        assertThat(task.leaseExpiresAt()).isCloseTo(before.plusSeconds(30), within(2, ChronoUnit.SECONDS));
        assertThat(taskRepository.findById(task.id()).orElseThrow()).isEqualTo(task);
    }

    @Test
    void skipsTasksScheduledInTheFuture() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(2));
        fixtures.scheduleIn(fixtures.task(runId, "step-02").id(), 60);

        assertThat(taskRepository.leaseBatch("worker-1", 10, 30))
                .extracting(TaskExecution::stepKey)
                .containsExactly("step-01");
    }

    @Test
    void neverLeasesBlockedTasks() {
        UUID runId = fixtures.createRun(DagFixtures.diamond());

        assertThat(taskRepository.leaseBatch("worker-1", 10, 30))
                .extracting(TaskExecution::stepKey)
                .containsExactly("A");
        assertThat(fixtures.statuses(runId)).containsEntry("B", TaskStatus.BLOCKED)
                .containsEntry("C", TaskStatus.BLOCKED)
                .containsEntry("D", TaskStatus.BLOCKED);
    }

    @Test
    void returnsNothingOnceEverythingIsLeased() {
        fixtures.createRun(DagFixtures.independentRoots(3));

        assertThat(taskRepository.leaseBatch("worker-1", 10, 30)).hasSize(3);
        assertThat(taskRepository.leaseBatch("worker-2", 10, 30)).isEmpty();
    }
}
