package com.chronopulse.starter.kafka;

import com.chronopulse.api.TaskCallbackRequest;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.api.TaskDispatchResponse;
import com.chronopulse.starter.client.ChronoServerClient;
import com.chronopulse.starter.registry.ChronoTaskRegistry;
import com.chronopulse.starter.registry.TaskHandler;
import com.chronopulse.starter.registry.TaskInvoker;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs KAFKA_COMMAND steps. The server published the dispatch request and kept the task LEASED, so
 * this side owns the lease now: it renews it while the step runs and reports the result through the
 * callback API. If this service dies mid-step, the renewals stop, the lease runs out, and the server
 * retries the task.
 *
 * <p>Two rules from plan/phase-11 (B1, B2):
 * <ul>
 *   <li><b>Check before running.</b> The first heartbeat is sent before the method is called. If the
 *       server answers 4xx, a newer attempt owns the task or the command waited too long in the topic:
 *       it is stale and skipped. If the server cannot be reached, the step runs anyway (at least once).
 *   <li><b>Only a 4xx is a final "no".</b> A 5xx, 429 or network error while reporting the result is
 *       retried with growing pauses, and the lease is renewed the whole time.
 * </ul>
 */
public class ChronoKafkaCommandListener implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ChronoKafkaCommandListener.class);
    /** Pauses before the 2nd to 5th try to report a result: 15 s in all, inside the 30 s lease. */
    static final java.util.List<Duration> CALLBACK_RETRY_DELAYS =
            java.util.List.of(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4), Duration.ofSeconds(8));

    private final ChronoTaskRegistry registry;
    private final TaskInvoker invoker;
    private final ChronoServerClient server;
    private final JsonMapper mapper;
    private final Duration heartbeatInterval;
    private final ScheduledExecutorService heartbeats =
            Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("chronopulse-heartbeat").factory());

    public ChronoKafkaCommandListener(ChronoTaskRegistry registry, TaskInvoker invoker, ChronoServerClient server,
                                      JsonMapper mapper, Duration heartbeatInterval) {
        this.registry = registry;
        this.invoker = invoker;
        this.server = server;
        this.mapper = mapper;
        this.heartbeatInterval = heartbeatInterval;
    }

    @KafkaListener(
            topics = "${chronopulse.client.kafka.command-topic}",
            groupId = "${chronopulse.client.kafka.group-id:${spring.application.name}}")
    public void onCommand(String payload) {
        TaskDispatchRequest dispatch = mapper.readValue(payload, TaskDispatchRequest.class);
        if (!stillOurs(dispatch)) {
            return;
        }
        long interval = heartbeatInterval.toMillis();
        ScheduledFuture<?> renewal = heartbeats.scheduleAtFixedRate(() -> renew(dispatch), interval, interval,
                TimeUnit.MILLISECONDS);
        try {
            Optional<TaskHandler> handler = registry.find(dispatch.workflowName(), dispatch.stepKey());
            TaskCallbackRequest result;
            if (handler.isEmpty()) {
                result = TaskCallbackRequest.failed(dispatch.fencingToken(), "No @ChronoTask for workflow '%s' step '%s'"
                        .formatted(dispatch.workflowName(), dispatch.stepKey()), null);
            } else {
                TaskDispatchResponse response = invoker.invoke(handler.get(), dispatch);
                result = response.success()
                        ? TaskCallbackRequest.succeeded(dispatch.fencingToken(), response.output())
                        : TaskCallbackRequest.failed(dispatch.fencingToken(), response.errorMessage(),
                                response.stackTrace());
            }
            report(dispatch, result);
        } finally {
            // Only now: the lease must not run out while the result is still being reported.
            renewal.cancel(false);
        }
    }

    /**
     * One heartbeat before starting. A 4xx means this copy of the command is stale (a retry with a
     * newer fencing token exists, or the lease ran out while the command waited in the topic).
     */
    private boolean stillOurs(TaskDispatchRequest dispatch) {
        try {
            server.heartbeat(dispatch.taskId(), dispatch.fencingToken());
            return true;
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is4xxClientError()) {
                log.warn("Skipping a stale command for {}/{} (token {}): the server answered {}",
                        dispatch.workflowName(), dispatch.stepKey(), dispatch.fencingToken(), e.getStatusCode());
                return false;
            }
            log.warn("Could not check the lease of {}/{} ({}); running it anyway", dispatch.workflowName(),
                    dispatch.stepKey(), e.getStatusCode());
            return true;
        } catch (RestClientException e) {
            log.warn("Could not check the lease of {}/{} ({}); running it anyway", dispatch.workflowName(),
                    dispatch.stepKey(), e.getMessage());
            return true;
        }
    }

    private void renew(TaskDispatchRequest dispatch) {
        try {
            server.heartbeat(dispatch.taskId(), dispatch.fencingToken());
        } catch (RestClientResponseException e) {
            log.warn("Lease on {}/{} could not be renewed ({}); the server may have given the task to another attempt",
                    dispatch.workflowName(), dispatch.stepKey(), e.getStatusCode());
        } catch (RestClientException e) {
            log.warn("Heartbeat for {}/{} failed: {}", dispatch.workflowName(), dispatch.stepKey(), e.getMessage());
        }
    }

    private void report(TaskDispatchRequest dispatch, TaskCallbackRequest result) {
        int attempts = CALLBACK_RETRY_DELAYS.size() + 1;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            String problem;
            try {
                server.callback(dispatch.taskId(), result);
                log.info("{}/{} {} (run {}, token {}), reported back", dispatch.workflowName(), dispatch.stepKey(),
                        result.success() ? "ok" : "failed: " + result.errorMessage(), dispatch.workflowRunId(),
                        dispatch.fencingToken());
                return;
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().is4xxClientError() && e.getStatusCode().value() != 429) {
                    // 409: a newer attempt owns the task; retrying cannot change that.
                    log.warn("Server rejected the result of {}/{} ({}): {}", dispatch.workflowName(),
                            dispatch.stepKey(), e.getStatusCode(), e.getResponseBodyAsString());
                    return;
                }
                problem = e.getStatusCode().toString();
            } catch (RestClientException e) {
                problem = e.getMessage();
            }
            log.warn("Callback for {}/{} failed (attempt {}/{}): {}", dispatch.workflowName(), dispatch.stepKey(),
                    attempt, attempts, problem);
            if (attempt < attempts && !pause(CALLBACK_RETRY_DELAYS.get(attempt - 1))) {
                break;
            }
        }
        log.error("Gave up reporting {}/{}; the server will retry the task once its lease runs out",
                dispatch.workflowName(), dispatch.stepKey());
    }

    private static boolean pause(Duration delay) {
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public void destroy() {
        heartbeats.shutdownNow();
    }
}
