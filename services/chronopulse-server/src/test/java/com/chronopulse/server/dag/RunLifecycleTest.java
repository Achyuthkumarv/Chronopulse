package com.chronopulse.server.dag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.domain.WorkflowRun;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;

class RunLifecycleTest extends IntegrationTest {

    @Autowired
    DagProgressionService dag;

    @Autowired
    RunLifecycleService lifecycle;

    @Test
    void aRunCompletesWhenItsLastTaskCompletes() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(2));
        List<TaskExecution> leased = taskRepository.leaseBatch("w", 10, 30);

        dag.completeTask(leased.get(0).id(), leased.get(0).fencingToken(), "{}");
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.RUNNING);

        dag.completeTask(leased.get(1).id(), leased.get(1).fencingToken(), "{}");
        WorkflowRun run = fixtures.run(runId);
        assertThat(run.status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(run.finishedAt()).isNotNull();
        assertThat(run.failureReason()).isNull();
    }

    @Test
    void finishingIsIdempotent() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        dag.completeTask(leased.id(), leased.fencingToken(), "{}");
        WorkflowRun finished = fixtures.run(runId);

        Optional<RunStatus> again = tx.execute(status -> lifecycle.onTaskTerminal(runId));

        assertThat(again).isEmpty();
        assertThat(fixtures.run(runId)).isEqualTo(finished);
    }

    @Test
    void aDeadRootSkipsTheWholeChainAndFailsTheRunAtOnce() {
        Map<String, List<String>> chain = new LinkedHashMap<>();
        chain.put("A", List.of());
        chain.put("B", List.of("A"));
        chain.put("C", List.of("B"));
        UUID runId = fixtures.createRun(chain);
        fixtures.setMaxRetries(runId, "A", 0);
        TaskExecution a = taskRepository.leaseBatch("w", 1, 30).getFirst();

        assertThat(dag.failTask(a.id(), a.fencingToken(), "boom", null)).isEqualTo(FailureOutcome.DEAD_LETTERED);

        assertThat(fixtures.statuses(runId)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "A", TaskStatus.DEAD_LETTER, "B", TaskStatus.SKIPPED, "C", TaskStatus.SKIPPED));
        assertThat(fixtures.task(runId, "C").lastError()).isEqualTo("Skipped: an upstream step failed");
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.FAILED);
        assertThat(fixtures.run(runId).failureReason()).isEqualTo("Dead-lettered: A");
    }

    @Test
    void refusesToRunOutsideTheTransactionThatEndedTheTask() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));

        assertThatThrownBy(() -> lifecycle.onTaskTerminal(runId))
                .isInstanceOf(IllegalTransactionStateException.class);
    }
}
