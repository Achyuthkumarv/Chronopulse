package com.chronopulse.server.config;

import com.chronopulse.server.dag.RunLifecycleService;
import com.chronopulse.server.dispatch.HttpCallbackDispatcher;
import com.chronopulse.server.engine.BackoffPolicy;
import com.chronopulse.server.engine.LeaseHeartbeatManager;
import com.chronopulse.server.engine.LeaseReaper;
import com.chronopulse.server.engine.LeaseService;
import com.chronopulse.server.engine.TaskRunner;
import com.chronopulse.server.engine.WorkerIdentity;
import com.chronopulse.server.engine.WorkerPoller;
import com.chronopulse.server.metrics.ChronoMetrics;
import com.chronopulse.server.repository.TaskExecutionRepository;
import com.chronopulse.server.repository.WorkflowRunRepository;
import com.chronopulse.server.telemetry.TelemetryPublisher;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the execution engine from {@link ChronoProperties}. The engine classes take plain values in
 * their constructors, so tests can build them with different limits without new Spring contexts.
 */
@Configuration(proxyBeanMethods = false)
class EngineConfig {

    private static final Logger log = LoggerFactory.getLogger(EngineConfig.class);

    @Bean
    WorkerIdentity workerIdentity(ChronoProperties properties) {
        WorkerIdentity identity = WorkerIdentity.from(properties.workerId());
        log.info("This instance leases tasks as worker '{}'", identity.id());
        return identity;
    }

    @Bean
    HttpCallbackDispatcher httpCallbackDispatcher(JsonMapper mapper, ChronoProperties properties) {
        ChronoProperties.Dispatch dispatch = properties.dispatch();
        if (ChronoProperties.Dispatch.DEV_SECRET.equals(dispatch.hmacSecret())) {
            log.warn("Signing dispatches with the built-in development secret; "
                    + "set CHRONOPULSE_HMAC_SECRET anywhere other than a local machine");
        }
        return new HttpCallbackDispatcher(mapper, dispatch.hmacSecret(),
                Duration.ofMillis(dispatch.connectTimeoutMs()), Clock.systemUTC());
    }

    @Bean
    WorkerPoller workerPoller(LeaseService leases, TaskRunner runner, WorkerIdentity identity,
                              ChronoProperties properties) {
        ChronoProperties.Worker worker = properties.worker();
        return new WorkerPoller(leases, runner, identity.id(), worker.maxConcurrency(), worker.batchSize(),
                worker.leaseSeconds());
    }

    @Bean
    BackoffPolicy backoffPolicy(ChronoProperties properties) {
        ChronoProperties.Retry retry = properties.retry();
        return new BackoffPolicy(Duration.ofMillis(retry.baseMs()), Duration.ofMillis(retry.capMs()), retry.jitter(),
                threadLocalRandom());
    }

    /**
     * Each calling thread draws from its own {@link ThreadLocalRandom}. Two reasons not to use
     * {@code RandomGenerator.getDefault()}: its generator lives in the {@code jdk.random} module, which slimmed
     * Java runtimes (such as the eclipse-temurin JRE image) leave out, so the server failed to start there;
     * and one shared instance of it is not safe when several worker threads schedule retries at once.
     */
    static RandomGenerator threadLocalRandom() {
        return () -> ThreadLocalRandom.current().nextLong();
    }

    @Bean
    LeaseHeartbeatManager leaseHeartbeatManager(TaskExecutionRepository tasks, ChronoProperties properties) {
        ChronoProperties.Worker worker = properties.worker();
        if (worker.heartbeatMs() * 2 >= worker.leaseSeconds() * 1000L) {
            log.warn("Heartbeat every {} ms is not well under half of the {} s lease; healthy tasks may be reclaimed",
                    worker.heartbeatMs(), worker.leaseSeconds());
        }
        LeaseHeartbeatManager manager = new LeaseHeartbeatManager(tasks, worker.leaseSeconds());
        if (properties.scheduling().enabled()) {
            manager.start(Duration.ofMillis(worker.heartbeatMs()));
        }
        return manager;
    }

    @Bean
    LeaseReaper leaseReaper(TaskExecutionRepository tasks, WorkflowRunRepository runs, RunLifecycleService lifecycle,
                            TelemetryPublisher telemetry, TransactionTemplate tx, ChronoMetrics metrics,
                            BackoffPolicy backoff, ChronoProperties properties) {
        return new LeaseReaper(tasks, runs, lifecycle, telemetry, tx, metrics, backoff, properties.reaper().batchSize());
    }
}
