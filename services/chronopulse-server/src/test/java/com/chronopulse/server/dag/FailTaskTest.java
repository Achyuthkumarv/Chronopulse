package com.chronopulse.server.dag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.StaleFencingTokenException;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class FailTaskTest extends IntegrationTest {

    @Autowired
    DagProgressionService dag;

    @Test
    void aFailureWithRetriesLeftIsRescheduledAfterABackoff() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();

        FailureOutcome outcome = dag.failTask(leased.id(), leased.fencingToken(), "ledger down", "trace");

        assertThat(outcome).isEqualTo(FailureOutcome.RETRY_SCHEDULED);
        TaskExecution after = taskRepository.findById(leased.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TaskStatus.PENDING);
        assertThat(after.lastError()).isEqualTo("ledger down");
        assertThat(after.scheduledAt()).isBetween(Instant.now().plusMillis(1_300), Instant.now().plusMillis(2_500));
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.RUNNING);
    }

    @Test
    void theFourthFailureOfAStepWithThreeRetriesDeadLettersItAndFailsTheRun() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        UUID taskId = fixtures.task(runId, "step-01").id();

        for (int attempt = 1; attempt <= 3; attempt++) {
            TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
            assertThat(leased.attemptCount()).isEqualTo(attempt);
            assertThat(dag.failTask(taskId, leased.fencingToken(), "boom " + attempt, null))
                    .isEqualTo(FailureOutcome.RETRY_SCHEDULED);
            fixtures.makeDueNow(taskId);
        }
        TaskExecution fourth = taskRepository.leaseBatch("w", 1, 30).getFirst();
        assertThat(dag.failTask(taskId, fourth.fencingToken(), "boom 4", "final trace"))
                .isEqualTo(FailureOutcome.DEAD_LETTERED);

        TaskExecution dead = taskRepository.findById(taskId).orElseThrow();
        assertThat(dead.status()).isEqualTo(TaskStatus.DEAD_LETTER);
        assertThat(dead.attemptCount()).isEqualTo(4);
        assertThat(dead.finishedAt()).isNotNull();
        assertThat(dead.lastError()).isEqualTo("boom 4");
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.FAILED);
        assertThat(fixtures.run(runId).failureReason()).isEqualTo("Dead-lettered: step-01");
    }

    @Test
    void aStaleTokenChangesNothing() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();

        assertThatThrownBy(() -> dag.failTask(leased.id(), leased.fencingToken() - 1, "zombie", null))
                .isInstanceOf(StaleFencingTokenException.class);

        TaskExecution after = taskRepository.findById(leased.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TaskStatus.LEASED);
        assertThat(after.lastError()).isNull();
    }
}
