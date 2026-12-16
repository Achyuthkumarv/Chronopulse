package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** A worker with two permits never leases a third task while two are still running. */
class WorkerPollerBackpressureTest extends IntegrationTest {

    @Autowired
    TaskRunner runner;

    @Autowired
    LeaseService leases;

    private WorkerPoller smallWorker;
    private final CountDownLatch release = new CountDownLatch(1);

    @BeforeEach
    void createSmallWorker() {
        smallWorker = new WorkerPoller(leases, runner, "small-worker", 2, 50, 30);
    }

    @AfterEach
    void closeSmallWorker() {
        release.countDown();
        smallWorker.close();
    }

    @Test
    void neverLeasesMoreThanItCanRun() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(5));
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxInFlight = new AtomicInteger();
        fakeDispatcher.respondWith(request -> {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            awaitLatch(release);
            inFlight.decrementAndGet();
            return DispatchResult.succeeded("{}", 1);
        });

        assertThat(smallWorker.poll()).isEqualTo(2);
        assertThat(smallWorker.poll()).as("both permits are in use, so nothing is leased").isZero();
        assertThat(smallWorker.availablePermits()).isZero();
        assertThat(countByStatus(runId)).containsEntry(TaskStatus.LEASED, 2L).containsEntry(TaskStatus.PENDING, 3L);
        // The two leased tasks start on other threads. Release them only once both are inside the
        // dispatcher; otherwise, on a busy machine, the first can finish before the second starts.
        await().atMost(Duration.ofSeconds(10)).until(() -> inFlight.get() == 2);

        release.countDown();
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            smallWorker.poll();
            return countByStatus(runId).getOrDefault(TaskStatus.COMPLETED, 0L) == 5L;
        });
        assertThat(maxInFlight.get()).isEqualTo(2);
    }

    private Map<TaskStatus, Long> countByStatus(UUID runId) {
        return fixtures.statuses(runId).values().stream()
                .collect(Collectors.groupingBy(status -> status, Collectors.counting()));
    }
}
