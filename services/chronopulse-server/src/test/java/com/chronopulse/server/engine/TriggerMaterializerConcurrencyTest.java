package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.server.service.WorkflowRegistrationService;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.Workflows;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;

/** Several server instances run the cron loop at once; a due tick must still fire exactly once. */
class TriggerMaterializerConcurrencyTest extends IntegrationTest {

    private static final int INSTANCES = 4;

    @Autowired
    TriggerMaterializer materializer;

    @Autowired
    WorkflowRegistrationService registration;

    @RepeatedTest(5)
    void concurrentPassesFireADueTickOnce() throws Exception {
        registration.register(Workflows.withCron("ticker", "*/10 * * * * *"));
        jdbc.sql("UPDATE workflow_definitions SET next_run_at = NOW() - INTERVAL '1 second'").update();

        CyclicBarrier startTogether = new CyclicBarrier(INSTANCES);
        ExecutorService instances = Executors.newFixedThreadPool(INSTANCES);
        try {
            List<Future<Integer>> fired = new ArrayList<>();
            for (int i = 0; i < INSTANCES; i++) {
                fired.add(instances.submit(() -> {
                    startTogether.await(5, TimeUnit.SECONDS);
                    return materializer.tick();
                }));
            }
            int total = 0;
            for (Future<Integer> f : fired) {
                total += f.get(10, TimeUnit.SECONDS);
            }

            assertThat(total).isEqualTo(1);
            assertThat(jdbc.sql("SELECT count(*) FROM workflow_runs").query(Integer.class).single()).isEqualTo(1);
        } finally {
            instances.shutdownNow();
        }
    }
}
