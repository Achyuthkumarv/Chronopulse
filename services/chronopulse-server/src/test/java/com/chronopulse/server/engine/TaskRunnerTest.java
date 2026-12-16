package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.server.dag.CompletionResult;
import com.chronopulse.server.dag.DagProgressionService;
import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.dispatch.DispatcherRegistry;
import com.chronopulse.server.domain.RunStatus;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.chronopulse.server.json.JsonCodec;
import com.chronopulse.server.metrics.ChronoMetrics;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.dao.TransientDataAccessResourceException;
import com.chronopulse.server.support.DagFixtures;
import com.chronopulse.server.support.IntegrationTest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class TaskRunnerTest extends IntegrationTest {

    @Autowired
    TaskRunner runner;

    @Autowired
    LeaseReaper reaper;

    @Autowired
    DagProgressionService dag;

    @Autowired
    DispatcherRegistry dispatchers;

    @Autowired
    LeaseHeartbeatManager heartbeats;

    @Autowired
    ChronoMetrics metrics;

    @Autowired
    JsonCodec json;

    @Test
    void aKafkaCommandGetsTheStepTimeoutToBePickedUp() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        jdbc.sql("UPDATE task_executions SET timeout_ms = 120000").update();
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        fakeDispatcher.respondWith(request -> DispatchResult.accepted(3));

        runner.run(leased);

        TaskExecution after = taskRepository.findById(leased.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TaskStatus.LEASED);
        assertThat(after.leaseExpiresAt()).as("the 30 s lease was stretched to the 120 s pickup deadline")
                .isBetween(Instant.now().plusSeconds(110), Instant.now().plusSeconds(121));
        assertThat(reaper.reap()).as("a command waiting in the topic is not reclaimed after 30 s")
                .isEqualTo(new LeaseReaper.ReapResult(0, 0));
    }

    @Test
    void aDatabaseErrorWhileRecordingASuccessIsRetriedInsteadOfLosingTheResult() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        fixtures.setMaxRetries(runId, "step-01", 0); // the final attempt: losing its result would dead-letter it
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        fakeDispatcher.respondWith(request -> DispatchResult.succeeded("{\"ok\": true}", 5));
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger trackedWhileFailing = new AtomicInteger();
        DagProgressionService flaky = new DagProgressionService(null, null, null, null, null) {
            @Override
            public CompletionResult completeTask(UUID taskId, long fencingToken, String outputJson) {
                if (calls.incrementAndGet() == 1) {
                    trackedWhileFailing.set(heartbeats.trackedCount());
                    throw new TransientDataAccessResourceException("connection reset");
                }
                return dag.completeTask(taskId, fencingToken, outputJson);
            }
        };
        TaskRunner runnerWithFlakyDatabase = new TaskRunner(runRepository, taskRepository, dispatchers, flaky,
                heartbeats, metrics, json);

        long started = System.nanoTime();
        runnerWithFlakyDatabase.run(leased);

        assertThat(calls).hasValue(2);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(500));
        assertThat(trackedWhileFailing).as("the lease is still renewed while the write is retried").hasValue(1);
        assertThat(fixtures.statusOf(runId, "step-01")).isEqualTo(TaskStatus.COMPLETED);
        assertThat(fixtures.run(runId).status()).isEqualTo(RunStatus.COMPLETED);
        assertThat(heartbeats.trackedCount()).isZero();
    }

    @Test
    void aFailedAttemptGoesBackToPendingWithTheErrorRecorded() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        fakeDispatcher.respondWith(request -> DispatchResult.failed("ledger down", "at Ledger.call(Ledger.java:42)", 7));

        runner.run(leased);

        TaskExecution after = taskRepository.findById(leased.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TaskStatus.PENDING);
        assertThat(after.lastError()).isEqualTo("ledger down");
        assertThat(after.lastStackTrace()).contains("Ledger.java:42");
        assertThat(after.workerId()).isNull();
        assertThat(after.leaseExpiresAt()).isNull();
        assertThat(after.attemptCount()).isEqualTo(1);
        // Attempt 1 failed: retry after the 2 s base delay, plus or minus 20 % jitter.
        assertThat(after.scheduledAt()).isBetween(Instant.now().plusMillis(1_300), Instant.now().plusMillis(2_500));
    }

    @Test
    void aLateResultFromAReassignedLeaseChangesNothing() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        TaskExecution firstLease = taskRepository.leaseBatch("worker-1", 1, 30).getFirst();
        // The lease is taken away (in phase 5 the reaper does this) and another worker leases the task.
        jdbc.sql("UPDATE task_executions SET status = 'PENDING', scheduled_at = NOW() - INTERVAL '1 second'").update();
        TaskExecution secondLease = taskRepository.leaseBatch("worker-2", 1, 30).getFirst();
        fakeDispatcher.respondWith(request -> DispatchResult.succeeded("{\"late\": true}", 1));

        runner.run(firstLease); // the zombie finishes; must not throw, must not change anything

        TaskExecution after = taskRepository.findById(firstLease.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(TaskStatus.LEASED);
        assertThat(after.workerId()).isEqualTo("worker-2");
        assertThat(after.fencingToken()).isEqualTo(secondLease.fencingToken()).isEqualTo(2);
        assertThat(after.outputPayload()).isNull();
        assertThat(fixtures.sharedContext(runId)).isEqualTo("{}");
    }

    @Test
    void theRequestCarriesTheInputTheSharedContextAndTheLeaseToken() {
        UUID runId = fixtures.createRun(DagFixtures.independentRoots(1));
        jdbc.sql("UPDATE task_executions SET input_payload = CAST('{\"date\": \"2026-11-23\"}' AS jsonb)").update();
        runRepository.mergeSharedContext(runId, "earlier", "{\"rows\": 7}");
        TaskExecution leased = taskRepository.leaseBatch("w", 1, 30).getFirst();
        fakeDispatcher.respondWith(request -> DispatchResult.succeeded("{}", 1));

        runner.run(leased);

        TaskDispatchRequest sent = fakeDispatcher.requests().getFirst();
        assertThat(sent.taskId()).isEqualTo(leased.id());
        assertThat(sent.workflowRunId()).isEqualTo(runId);
        assertThat(sent.fencingToken()).isEqualTo(leased.fencingToken());
        assertThat(sent.stepInput()).containsEntry("date", "2026-11-23");
        assertThat(sent.sharedContext()).containsKey("earlier");
    }
}
