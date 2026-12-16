package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.server.dag.DagProgressionService;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class LeaseReaperTest extends IntegrationTest {

    @Autowired
    LeaseReaper reaper;

    @Autowired
    DagProgressionService dag;

    @Test
    void anExpiredLeaseWithRetriesLeftGoesBackToPendingAfterABackoff() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("crashed-worker", 1, 30).getFirst();
        fixtures.expireLease(leased.id());

        assertThat(reaper.reap()).isEqualTo(new LeaseReaper.ReapResult(1, 0));

        TaskExecution after = taskRepository.findById(leased.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TaskStatus.PENDING);
        assertThat(after.workerId()).isNull();
        assertThat(after.leaseExpiresAt()).isNull();
        assertThat(after.lastError()).contains("crashed-worker").contains("attempt 1");
        assertThat(after.scheduledAt()).isBetween(Instant.now().plusMillis(1_300), Instant.now().plusMillis(2_500));
    }

    @Test
    void theReapersBackoffNeverExceedsTheCap() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        fixtures.setMaxRetries(runId, "step-01", 20);
        TaskExecution leased = taskRepository.leaseBatch("crashed-worker", 1, 30).getFirst();
        // Attempt 10: 2 s x 2^9 = 1024 s, well over the 300 s cap whatever the jitter.
        jdbc.sql("UPDATE task_executions SET attempt_count = 10").update();
        fixtures.expireLease(leased.id());

        reaper.reap();

        assertThat(taskRepository.findById(leased.id()).orElseThrow().scheduledAt())
                .isBetween(Instant.now().plusSeconds(298), Instant.now().plusSeconds(300));
    }

    @Test
    void anExpiredLeaseOnTheFinalAttemptIsDeadLettered() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        fixtures.setMaxRetries(runId, "step-01", 0);
        TaskExecution leased = taskRepository.leaseBatch("crashed-worker", 1, 30).getFirst();
        fixtures.expireLease(leased.id());

        assertThat(reaper.reap()).isEqualTo(new LeaseReaper.ReapResult(0, 1));

        assertThat(fixtures.statusOf(runId, "step-01")).isEqualTo(TaskStatus.DEAD_LETTER);
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.FAILED);
    }

    @Test
    void liveLeasesAreLeftAlone() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(2));
        taskRepository.leaseBatch("healthy-worker", 2, 30);

        assertThat(reaper.reap()).isEqualTo(new LeaseReaper.ReapResult(0, 0));
        assertThat(fixtures.statuses(runId).values()).containsOnly(TaskStatus.LEASED);
    }

    @Test
    void aDeadBranchSkipsItsDescendantsWhileIndependentBranchesFinish() {
        UUID runId = fixtures.createRun(DagFixtures.diamond());
        TaskExecution a = taskRepository.leaseBatch("w", 10, 30).getFirst();
        dag.completeTask(a.id(), a.fencingToken(), "{}");
        fixtures.setMaxRetries(runId, "B", 0);
        Map<String, TaskExecution> siblings = taskRepository.leaseBatch("w", 10, 30).stream()
                .collect(Collectors.toMap(TaskExecution::stepKey, Function.identity()));
        fixtures.expireLease(siblings.get("B").id());

        reaper.reap();

        assertThat(fixtures.statuses(runId)).containsEntry("B", TaskStatus.DEAD_LETTER)
                .containsEntry("C", TaskStatus.LEASED)
                .containsEntry("D", TaskStatus.SKIPPED);
        assertThat(fixtures.run(runId).status()).as("C is still running").isEqualTo(RunStatus.RUNNING);

        dag.completeTask(siblings.get("C").id(), siblings.get("C").fencingToken(), "{}");

        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.FAILED);
        assertThat(fixtures.run(runId).failureReason()).isEqualTo("Dead-lettered: B");
        assertThat(fixtures.run(runId).finishedAt()).isNotNull();
    }
}
