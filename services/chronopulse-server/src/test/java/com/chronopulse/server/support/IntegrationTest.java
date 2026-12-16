package com.chronopulse.server.support;

import com.chronopulse.server.TestcontainersConfiguration;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Base for tests that need the full application against a real Postgres.
 *
 * <p>Deliberately not {@code @Transactional}: the behaviour under test (row locks, SKIP LOCKED,
 * READ COMMITTED visibility between sessions) only exists with real commits. Tables are truncated
 * before each test instead of rolling back after it.
 *
 * <p>Every integration test shares this exact configuration, so Spring builds one application
 * context (one Postgres container, one Tomcat on a random port) for the whole run. Background loops
 * are switched off; tests call {@code tick()} on them directly so nothing runs behind their back.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "chronopulse.scheduling.enabled=false")
@AutoConfigureRestTestClient
@Import({TestcontainersConfiguration.class, TestDispatchConfiguration.class})
public abstract class IntegrationTest {

    @Autowired
    protected RestTestClient http;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected TaskExecutionRepository taskRepository;

    @Autowired
    protected WorkflowRunRepository runRepository;

    @Autowired
    protected TransactionTemplate tx;

    @Autowired
    protected FakeDispatcher fakeDispatcher;

    protected DagFixtures fixtures;

    @BeforeEach
    void resetDatabase() {
        fakeDispatcher.reset();
        jdbc.sql("TRUNCATE task_executions, workflow_runs, workflow_definitions, outbox_events CASCADE").update();
        fixtures = new DagFixtures(jdbc, taskRepository, runRepository);
    }

    /** Number of sessions currently blocked waiting for a lock held by another session. */
    protected int sessionsWaitingOnLocks() {
        return jdbc.sql("""
                        SELECT count(*) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                        """)
                .query(Integer.class)
                .single();
    }

    /** Latch await that fails loudly instead of hanging a test forever. */
    protected static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new AssertionError("latch not released within 15 s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
    }
}
