package com.chronopulse.starter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.StepSpec;
import com.chronopulse.api.TaskCallbackRequest;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.starter.kafkaapp.KafkaTestApplication;
import com.chronopulse.starter.registry.WorkflowRegistrar;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/** A command arrives on Kafka; the step runs, its lease is renewed, and the result is called back. */
@SpringBootTest(classes = KafkaTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.application.name=invoice-service",
                "spring.kafka.consumer.auto-offset-reset=earliest",
                "chronopulse.client.callback-base-url=http://invoices:8081",
                "chronopulse.client.hmac-secret=x",
                "chronopulse.client.register-on-startup=false",
                "chronopulse.client.kafka.command-topic=invoice.commands",
                "chronopulse.client.kafka.heartbeat-ms=200"})
@Import(KafkaCommandListenerTest.KafkaBroker.class)
class KafkaCommandListenerTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class KafkaBroker {
        @Bean
        @ServiceConnection
        KafkaContainer kafkaContainer() {
            return new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
        }
    }

    private record Call(String path, String body) {
    }

    private static final int CONTROL_PLANE_PORT = freePort();
    private static final List<Call> CALLS = new CopyOnWriteArrayList<>();
    /** Tasks whose heartbeat the fake server answers with 409, as for a stale command. */
    private static final Set<String> STALE = ConcurrentHashMap.newKeySet();
    /** Per task: status codes to answer callbacks with, one per call, before falling back to 200. */
    private static final Map<String, ConcurrentLinkedDeque<Integer>> CALLBACK_STATUSES = new ConcurrentHashMap<>();
    private static HttpServer controlPlane;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    JsonMapper mapper;

    @Autowired
    WorkflowRegistrar registrar;

    @DynamicPropertySource
    static void controlPlaneUrl(DynamicPropertyRegistry registry) {
        registry.add("chronopulse.client.server-url", () -> "http://127.0.0.1:" + CONTROL_PLANE_PORT);
    }

    @BeforeAll
    static void startControlPlane() throws IOException {
        controlPlane = HttpServer.create(new InetSocketAddress("127.0.0.1", CONTROL_PLANE_PORT), 0);
        controlPlane.createContext("/api/v1/tasks/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            CALLS.add(new Call(path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            String taskId = path.split("/")[4];
            Integer scripted = path.endsWith("/callback") && CALLBACK_STATUSES.containsKey(taskId)
                    ? CALLBACK_STATUSES.get(taskId).poll() : null;
            int status = path.endsWith("/heartbeat") && STALE.contains(taskId) ? 409
                    : scripted != null ? scripted : 200;
            if (status != 200) {
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
                return;
            }
            String response = path.endsWith("/heartbeat")
                    ? "{\"taskId\":\"" + taskId + "\",\"leaseExpiresAt\":\"" + Instant.now().plusSeconds(30) + "\"}"
                    : "{\"taskId\":\"" + taskId + "\",\"outcome\":\"COMPLETED\"}";
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        controlPlane.start();
    }

    @AfterAll
    static void stopControlPlane() {
        controlPlane.stop(0);
    }

    @Test
    void registersKafkaStepsWithTheCommandTopicAsTarget() {
        RegisterWorkflowRequest invoices = registrar.requests().getFirst();

        assertThat(invoices.steps()).extracting(StepSpec::executionMode).containsOnly(ExecutionMode.KAFKA_COMMAND);
        assertThat(invoices.steps()).extracting(StepSpec::targetEndpoint).containsOnly("invoice.commands");
    }

    @Test
    void runsTheStepRenewsItsLeaseAndCallsBackWithTheOutput() {
        UUID taskId = UUID.randomUUID();
        send(new TaskDispatchRequest(UUID.randomUUID(), taskId, "invoices", "render", 3, Map.of("orderId", 42), Map.of()));

        TaskCallbackRequest result = awaitCallback(taskId);

        assertThat(result.success()).isTrue();
        assertThat(result.fencingToken()).isEqualTo(3);
        assertThat(result.output()).containsEntry("pdf", "invoice-42.pdf");
        assertThat(CALLS).filteredOn(c -> c.path().equals("/api/v1/tasks/" + taskId + "/heartbeat"))
                .as("the lease was renewed while the step ran")
                .isNotEmpty()
                .allSatisfy(c -> assertThat(c.body()).contains("\"fencingToken\":3"));
    }

    @Test
    void aFailingStepIsReportedAsAFailure() {
        UUID taskId = UUID.randomUUID();
        send(new TaskDispatchRequest(UUID.randomUUID(), taskId, "invoices", "explode", 1, Map.of(), Map.of()));

        TaskCallbackRequest result = awaitCallback(taskId);

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("printer on fire");
        assertThat(result.stackTrace()).contains("IllegalStateException");
    }

    @Test
    void aStaleCommandIsSkippedWithoutRunningTheStep() {
        UUID stale = UUID.randomUUID();
        STALE.add(stale.toString());
        send(new TaskDispatchRequest(UUID.randomUUID(), stale, "invoices", "render", 1, Map.of("orderId", 7), Map.of()));
        UUID fresh = UUID.randomUUID();
        send(new TaskDispatchRequest(UUID.randomUUID(), fresh, "invoices", "render", 2, Map.of("orderId", 8), Map.of()));

        awaitCallback(fresh); // the listener has moved past the stale command

        assertThat(CALLS).filteredOn(c -> c.path().contains(stale.toString()))
                .as("one heartbeat (the check), no callback")
                .extracting(Call::path).containsExactly("/api/v1/tasks/" + stale + "/heartbeat");
        assertThat(com.chronopulse.starter.kafkaapp.InvoiceSteps.RENDERED).doesNotContain(7).contains(8);
    }

    @Test
    void aServerErrorOnTheCallbackIsRetriedWhileTheLeaseIsKeptAlive() {
        UUID taskId = UUID.randomUUID();
        CALLBACK_STATUSES.put(taskId.toString(), new ConcurrentLinkedDeque<>(List.of(503)));
        send(new TaskDispatchRequest(UUID.randomUUID(), taskId, "invoices", "render", 4, Map.of("orderId", 9), Map.of()));

        String path = "/api/v1/tasks/" + taskId + "/callback";
        await().atMost(Duration.ofSeconds(30)).until(() -> CALLS.stream().filter(c -> c.path().equals(path)).count() == 2);

        List<String> order = CALLS.stream().filter(c -> c.path().contains(taskId.toString()))
                .map(c -> c.path().substring(c.path().lastIndexOf('/') + 1)).toList();
        int firstCallback = order.indexOf("callback");
        assertThat(order.subList(firstCallback, order.size()))
                .as("503, heartbeats during the 1 s pause, then the accepted retry")
                .startsWith("callback").contains("heartbeat").endsWith("callback");
    }

    private void send(TaskDispatchRequest command) {
        kafka.send("invoice.commands", command.workflowRunId().toString(), mapper.writeValueAsString(command)).join();
    }

    private TaskCallbackRequest awaitCallback(UUID taskId) {
        String path = "/api/v1/tasks/" + taskId + "/callback";
        await().atMost(Duration.ofSeconds(30)).until(() -> CALLS.stream().anyMatch(c -> c.path().equals(path)));
        return mapper.readValue(CALLS.stream().filter(c -> c.path().equals(path)).findFirst().orElseThrow().body(),
                TaskCallbackRequest.class);
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
