package com.chronopulse.server.dispatch;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.util.Throwables;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Dispatches KAFKA_COMMAND steps (spec 2.2 step 3): publishes the dispatch request to the topic named
 * by the step's target endpoint, keyed by run id, and returns ACCEPTED once the broker has it.
 *
 * <p>The task stays LEASED. The task runner then gives the command the step's {@code timeout_ms} to
 * be picked up: for a Kafka step that is how long it may wait in the topic. From there the owning
 * service is responsible for it: it renews the lease through {@code POST /api/v1/tasks/{id}/heartbeat}
 * while working and reports the result through {@code POST /api/v1/tasks/{id}/callback}. If it never
 * does, the lease runs out and the reaper retries the task like any other lost attempt. A copy of the
 * command that is picked up after that is stale: the service's first heartbeat gets 409 and it skips it.
 *
 * <p>Commands are not HMAC-signed: who may write to a topic is the broker's job (ACLs), and the
 * callback is guarded by the fencing token.
 */
@Component
public class KafkaCommandDispatcher implements TaskDispatcher {

    private static final long MAX_SEND_WAIT_MS = 10_000;

    private final KafkaOperations<String, String> kafka;
    private final JsonMapper mapper;

    public KafkaCommandDispatcher(KafkaOperations<String, String> kafka, JsonMapper mapper) {
        this.kafka = kafka;
        this.mapper = mapper;
    }

    @Override
    public boolean supports(ExecutionMode mode) {
        return mode == ExecutionMode.KAFKA_COMMAND;
    }

    @Override
    public DispatchResult dispatch(TaskExecution task, TaskDispatchRequest request) {
        long started = System.nanoTime();
        String topic = task.targetEndpoint();
        try {
            kafka.send(topic, request.workflowRunId().toString(), mapper.writeValueAsString(request))
                    .get(Math.min(task.timeoutMs(), MAX_SEND_WAIT_MS), TimeUnit.MILLISECONDS);
            return DispatchResult.accepted(elapsedMs(started));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DispatchResult.failed("Interrupted while publishing to " + topic, null, elapsedMs(started));
        } catch (Exception e) {
            return DispatchResult.failed("Could not publish the command to topic '%s': %s"
                    .formatted(topic, Throwables.message(e)), Throwables.stackTrace(e), elapsedMs(started));
        }
    }

    private static long elapsedMs(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }
}
