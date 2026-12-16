package com.chronopulse.starter.registry;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.OverlapPolicy;
import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.RegisterWorkflowResponse;
import com.chronopulse.api.StepSpec;
import com.chronopulse.starter.annotation.ChronoTask;
import com.chronopulse.starter.client.ChronoServerClient;
import com.chronopulse.starter.config.ChronoClientSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.util.ClassUtils;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Registers every scanned workflow with the server once the application is ready.
 *
 * <p>{@link ApplicationReadyEvent} rather than an earlier event: the server may dispatch the first
 * step the moment it learns the callback URL, so this service must already be accepting requests.
 * Registration runs on a background virtual thread and retries while the server is unreachable, so
 * a client never fails to start because the control plane is down. The server treats identical
 * content as a no-op, so registering on every startup is safe.
 */
public class WorkflowRegistrar implements ApplicationListener<ApplicationReadyEvent>, SmartInitializingSingleton,
        DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(WorkflowRegistrar.class);

    private final ChronoTaskRegistry registry;
    private final ChronoServerClient client;
    private final ChronoClientSettings settings;
    private volatile Thread worker;

    public WorkflowRegistrar(ChronoTaskRegistry registry, ChronoServerClient client, ChronoClientSettings settings) {
        this.registry = registry;
        this.client = client;
        this.settings = settings;
    }

    /** KAFKA_COMMAND steps need a topic and Kafka on the classpath; say so at startup, not at the first dispatch. */
    @Override
    public void afterSingletonsInstantiated() {
        List<String> kafkaSteps = registry.workflows().values().stream().flatMap(List::stream)
                .filter(h -> h.spec().mode() == ExecutionMode.KAFKA_COMMAND)
                .map(TaskHandler::describe)
                .toList();
        if (kafkaSteps.isEmpty()) {
            return;
        }
        if (!ClassUtils.isPresent("org.springframework.kafka.core.KafkaTemplate", getClass().getClassLoader())) {
            throw new IllegalStateException("KAFKA_COMMAND steps " + kafkaSteps
                    + " need Kafka: add spring-boot-starter-kafka to this service");
        }
        if (settings.kafkaCommandTopic() == null) {
            throw new IllegalStateException("KAFKA_COMMAND steps " + kafkaSteps
                    + " need chronopulse.client.kafka.command-topic to be set");
        }
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        if (!settings.registerOnStartup()) {
            return;
        }
        List<RegisterWorkflowRequest> requests = requests();
        if (requests.isEmpty()) {
            log.info("No @ChronoTask methods found; nothing to register with ChronoPulse");
            return;
        }
        worker = Thread.ofVirtual().name("chronopulse-registrar").start(() -> registerAll(requests));
    }

    /** What would be sent to the server: one request per workflow, steps sorted by key. */
    public List<RegisterWorkflowRequest> requests() {
        List<RegisterWorkflowRequest> requests = new ArrayList<>();
        for (Map.Entry<String, List<TaskHandler>> workflow : registry.workflows().entrySet()) {
            List<StepSpec> steps = workflow.getValue().stream().map(h -> {
                ChronoTask spec = h.spec();
                String target = spec.mode() == ExecutionMode.KAFKA_COMMAND
                        ? settings.kafkaCommandTopic()
                        : settings.executePath();
                return new StepSpec(spec.step(), List.of(spec.dependsOn()), spec.mode(), target, spec.maxRetries(),
                        spec.timeoutMs());
            }).toList();
            String cron = firstNonBlank(workflow.getValue().stream().map(h -> h.spec().cron()).toList());
            String zone = firstNonBlank(workflow.getValue().stream().map(h -> h.spec().timezone()).toList());
            OverlapPolicy overlap = workflow.getValue().stream().anyMatch(h -> h.spec().overlap() == OverlapPolicy.SKIP)
                    ? OverlapPolicy.SKIP : OverlapPolicy.ALLOW;
            requests.add(new RegisterWorkflowRequest(workflow.getKey(), settings.serviceName(),
                    settings.callbackBaseUrl(), cron, zone, null, steps, overlap));
        }
        return requests;
    }

    private void registerAll(List<RegisterWorkflowRequest> requests) {
        for (RegisterWorkflowRequest request : requests) {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    RegisterWorkflowResponse response = client.register(request);
                    log.info("Registered workflow {} v{} with ChronoPulse ({})", response.workflowName(),
                            response.version(), response.created() ? "new version" : "unchanged");
                    overrideWarning(request, response).ifPresent(log::warn);
                    break;
                } catch (RestClientResponseException e) {
                    if (e.getStatusCode().is4xxClientError()) {
                        log.error("ChronoPulse rejected workflow {}: {}", request.workflowName(),
                                e.getResponseBodyAsString());
                        break; // resending an invalid definition cannot help
                    }
                    pause(e);
                } catch (RestClientException e) {
                    pause(e);
                }
            }
        }
    }

    /**
     * Someone changed this workflow's cron through the server's API, and the server keeps that cron
     * instead of the one in the annotations. Says so in this service's log, where a developer who
     * just edited {@code @ChronoTask(cron = ...)} will look first.
     */
    static Optional<String> overrideWarning(RegisterWorkflowRequest request, RegisterWorkflowResponse response) {
        if (!response.cronOverridden() || Objects.equals(response.cronExpression(), request.cronExpression())) {
            return Optional.empty();
        }
        return Optional.of(("Workflow %s: the ChronoPulse server keeps %s, set through its API; @ChronoTask declares %s. "
                + "DELETE /api/v1/workflows/%s/schedule/override on the server to use the cron from the code.")
                .formatted(request.workflowName(), describe(response.cronExpression()),
                        describe(request.cronExpression()), request.workflowName()));
    }

    private static String describe(String cron) {
        return cron == null ? "no cron" : "cron '" + cron + "'";
    }

    private void pause(Exception e) {
        log.warn("ChronoPulse server at {} not reachable ({}); retrying in {} ms", settings.serverUrl(),
                e.getMessage(), settings.registrationRetry().toMillis());
        try {
            Thread.sleep(settings.registrationRetry());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static String firstNonBlank(List<String> values) {
        return values.stream().filter(v -> !v.isBlank()).map(String::trim).findFirst().orElse(null);
    }

    @Override
    public void destroy() {
        Thread running = worker;
        if (running != null) {
            running.interrupt();
        }
    }
}
