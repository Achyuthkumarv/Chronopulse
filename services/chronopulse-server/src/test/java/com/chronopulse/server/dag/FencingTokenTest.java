package com.chronopulse.server.dag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chronopulse.server.domain.StaleFencingTokenException;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskNotFoundException;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** A result is accepted only from the current lease, and only once. */
class FencingTokenTest extends IntegrationTest {

    @Autowired
    DagProgressionService dag;

    @Test
    void rejectsAResultCarryingAnOldTokenAndChangesNothing() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("worker-1", 1, 30).getFirst();
        assertThat(leased.fencingToken()).isEqualTo(1);

        assertThatThrownBy(() -> dag.completeTask(leased.id(), 0, "{\"zombie\":true}"))
                .isInstanceOf(StaleFencingTokenException.class);

        TaskExecution after = taskRepository.findById(leased.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TaskStatus.LEASED);
        assertThat(after.outputPayload()).isNull();
        assertThat(fixtures.sharedContext(runId)).isEqualTo("{}");
    }

    @Test
    void acceptsTheCurrentTokenExactlyOnce() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("worker-1", 1, 30).getFirst();

        dag.completeTask(leased.id(), leased.fencingToken(), "{\"rows\": 42}");

        TaskExecution done = taskRepository.findById(leased.id()).orElseThrow();
        assertThat(done.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(done.outputPayload()).isEqualTo("{\"rows\": 42}");
        assertThat(done.finishedAt()).isNotNull();
        assertThat(done.leaseExpiresAt()).isNull();
        assertThat(fixtures.sharedContext(runId)).isEqualTo("{\"step-01\": {\"rows\": 42}}");

        assertThatThrownBy(() -> dag.completeTask(leased.id(), leased.fencingToken(), "{\"rows\": 43}"))
                .as("a duplicate delivery of the same result is stale: the task is no longer LEASED")
                .isInstanceOf(StaleFencingTokenException.class);
        assertThat(taskRepository.findById(leased.id()).orElseThrow().outputPayload()).isEqualTo("{\"rows\": 42}");
    }

    @Test
    void rejectsCompletionOfATaskThatWasNeverLeased() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution pending = fixtures.task(runId, "step-01");

        assertThatThrownBy(() -> dag.completeTask(pending.id(), pending.fencingToken(), "{}"))
                .isInstanceOf(StaleFencingTokenException.class);
    }

    @Test
    void reportsUnknownTasks() {
        assertThatThrownBy(() -> dag.completeTask(UUID.randomUUID(), 1, "{}"))
                .isInstanceOf(TaskNotFoundException.class);
    }
}
