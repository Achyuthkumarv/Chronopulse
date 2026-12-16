package com.chronopulse.server.dag;

import static com.chronopulse.server.domain.TaskStatus.BLOCKED;
import static com.chronopulse.server.domain.TaskStatus.COMPLETED;
import static com.chronopulse.server.domain.TaskStatus.LEASED;
import static com.chronopulse.server.domain.TaskStatus.PENDING;
import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.springframework.beans.factory.annotation.Autowired;

/** Walks the diamond A -> (B, C) -> D one completion at a time. */
class DagUnblockTest extends IntegrationTest {

    @Autowired
    DagProgressionService dag;

    @Test
    void aJoinStepRunsOnlyAfterAllOfItsDependenciesComplete() throws Exception {
        UUID runId = fixtures.createRun(DagFixtures.diamond());
        assertThat(fixtures.statuses(runId)).containsExactlyInAnyOrderEntriesOf(
                Map.of("A", PENDING, "B", BLOCKED, "C", BLOCKED, "D", BLOCKED));

        TaskExecution a = taskRepository.leaseBatch("w", 10, 30).getFirst();
        CompletionResult afterA = dag.completeTask(a.id(), a.fencingToken(), "{\"rows\": 3}");

        assertThat(afterA.unblockedCount()).isEqualTo(2);
        assertThat(fixtures.statuses(runId)).containsExactlyInAnyOrderEntriesOf(
                Map.of("A", COMPLETED, "B", PENDING, "C", PENDING, "D", BLOCKED));
        JSONAssert.assertEquals("{\"A\": {\"rows\": 3}}", fixtures.sharedContext(runId), true);

        Map<String, TaskExecution> siblings = taskRepository.leaseBatch("w", 10, 30).stream()
                .collect(Collectors.toMap(TaskExecution::stepKey, Function.identity()));
        assertThat(siblings).containsOnlyKeys("B", "C");

        CompletionResult afterB = dag.completeTask(siblings.get("B").id(), siblings.get("B").fencingToken(), "{\"b\": 1}");
        assertThat(afterB.unblockedCount()).as("C is still running, so D must wait").isZero();
        assertThat(fixtures.statuses(runId)).containsEntry("C", LEASED).containsEntry("D", BLOCKED);

        CompletionResult afterC = dag.completeTask(siblings.get("C").id(), siblings.get("C").fencingToken(), "{\"c\": 2}");
        assertThat(afterC.unblockedCount()).isEqualTo(1);
        assertThat(fixtures.statusOf(runId, "D")).isEqualTo(PENDING);
        JSONAssert.assertEquals(
                "{\"A\": {\"rows\": 3}, \"B\": {\"b\": 1}, \"C\": {\"c\": 2}}", fixtures.sharedContext(runId), true);
    }
}
