package com.chronopulse.server.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.engine.WorkerPoller;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PrometheusEndpointTest extends IntegrationTest {

    @Autowired
    WorkerPoller poller;

    @Autowired
    QueueGauges gauges;

    @Test
    void exportsEngineMetrics() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(3));
        gauges.refresh();
        assertThat(scrape()).contains("chronopulse_tasks_pending 3.0", "chronopulse_tasks_due 3.0");

        fakeDispatcher.respondWith(request -> DispatchResult.succeeded("{}", 5));
        poller.poll();
        await().atMost(Duration.ofSeconds(5)).until(() -> fixtures.statuses(runId).values().stream()
                .allMatch(status -> status == TaskStatus.COMPLETED));
        gauges.refresh();

        assertThat(scrape())
                .contains("chronopulse_tasks_pending 0.0")
                .containsPattern("chronopulse_tasks_completed_total\\{step=\"step-01\",workflow=\"wf-[^\"]+\"} 1.0")
                .containsPattern("chronopulse_dispatch_seconds_count\\{outcome=\"success\",step=\"step-02\"")
                .contains("chronopulse_worker_permits_available");
    }

    private String scrape() {
        return http.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
    }
}
