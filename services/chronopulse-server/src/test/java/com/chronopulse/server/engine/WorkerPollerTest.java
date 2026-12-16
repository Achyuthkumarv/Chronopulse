package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.server.config.ChronoProperties;
import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.FakeDispatcher;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WorkerPollerTest extends IntegrationTest {

    @Autowired
    WorkerPoller poller;

    @Autowired
    ChronoProperties properties;

    @Test
    void leasesEveryDueTaskRunsItOnAVirtualThreadAndCompletesIt() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(20));
        fakeDispatcher.respondWith(request -> DispatchResult.succeeded("{\"ok\": true}", 1));

        assertThat(poller.poll()).isEqualTo(20);

        await().atMost(Duration.ofSeconds(10)).until(() -> fixtures.statuses(runId).values().stream()
                .allMatch(status -> status == TaskStatus.COMPLETED));
        assertThat(fakeDispatcher.requests()).hasSize(20)
                .extracting(TaskDispatchRequest::taskId).doesNotHaveDuplicates();
        assertThat(fakeDispatcher.calls()).allMatch(FakeDispatcher.Call::onVirtualThread);
        await().atMost(Duration.ofSeconds(5))
                .until(() -> poller.availablePermits() == properties.worker().maxConcurrency());
    }

    @Test
    void walksAWholeDagAndEachStepSeesItsUpstreamOutputs() {
        UUID runId = fixtures.createRun(DagFixtures.diamond());
        fakeDispatcher.respondWith(request ->
                DispatchResult.succeeded("{\"from\": \"" + request.stepKey() + "\"}", 1));

        await().atMost(Duration.ofSeconds(10)).until(() -> {
            poller.poll();
            return fixtures.statusOf(runId, "D") == TaskStatus.COMPLETED;
        });

        TaskDispatchRequest join = fakeDispatcher.requests().stream()
                .filter(r -> r.stepKey().equals("D")).findFirst().orElseThrow();
        assertThat(join.sharedContext()).containsOnlyKeys("A", "B", "C");
        assertThat(join.workflowName()).startsWith("wf-");
        assertThat(fakeDispatcher.requests()).extracting(TaskDispatchRequest::stepKey)
                .startsWith("A").endsWith("D");
    }
}
