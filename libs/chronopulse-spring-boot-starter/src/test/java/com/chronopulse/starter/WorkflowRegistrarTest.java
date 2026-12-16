package com.chronopulse.starter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.OverlapPolicy;
import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.RegisterWorkflowResponse;
import com.chronopulse.api.StepSpec;
import com.chronopulse.starter.testapp.TestApplication;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The client starts while the control plane is down, keeps retrying, and registers every workflow
 * once the control plane appears.
 */
@SpringBootTest(classes = TestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.application.name=starter-test-app",
        "chronopulse.client.callback-base-url=http://orders:8081",
        "chronopulse.client.hmac-secret=x",
        "chronopulse.client.registration-retry-ms=100"})
class WorkflowRegistrarTest {

    private static final int CONTROL_PLANE_PORT = freePort();
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private HttpServer controlPlane;
    private final List<RegisterWorkflowRequest> received = new CopyOnWriteArrayList<>();

    @DynamicPropertySource
    static void controlPlaneUrl(DynamicPropertyRegistry registry) {
        registry.add("chronopulse.client.server-url", () -> "http://127.0.0.1:" + CONTROL_PLANE_PORT);
    }

    @AfterEach
    void stopControlPlane() {
        if (controlPlane != null) {
            controlPlane.stop(0);
        }
    }

    @Test
    void registersEveryWorkflowOnceTheServerAppears() throws IOException {
        // The application context is already running, although nothing listens on the port yet.
        startControlPlane();

        await().atMost(Duration.ofSeconds(10)).until(() -> received.size() == 2);

        RegisterWorkflowRequest orders = received.stream()
                .filter(r -> r.workflowName().equals("orders")).findFirst().orElseThrow();
        assertThat(orders).isEqualTo(new RegisterWorkflowRequest(
                "orders", "starter-test-app", "http://orders:8081", "0 0 * * * *", "Asia/Kolkata", null, List.of(
                new StepSpec("charge", List.of("reserve"), ExecutionMode.HTTP_CALLBACK, "/chronopulse/execute", 5, 10_000),
                new StepSpec("notify", List.of("charge"), ExecutionMode.HTTP_CALLBACK, "/chronopulse/execute", 3, 30_000),
                new StepSpec("reserve", List.of(), ExecutionMode.HTTP_CALLBACK, "/chronopulse/execute", 3, 30_000)),
                OverlapPolicy.SKIP)); // declared on one step, it applies to the whole workflow
        assertThat(received.stream().filter(r -> r.workflowName().equals("chaos")).findFirst().orElseThrow().overlap())
                .isEqualTo(OverlapPolicy.ALLOW);
        assertThat(received).extracting(RegisterWorkflowRequest::workflowName).containsExactlyInAnyOrder("orders", "chaos");
    }

    private void startControlPlane() throws IOException {
        controlPlane = HttpServer.create(new InetSocketAddress("127.0.0.1", CONTROL_PLANE_PORT), 0);
        controlPlane.createContext("/api/v1/workflows/register", exchange -> {
            RegisterWorkflowRequest request = MAPPER.readValue(exchange.getRequestBody().readAllBytes(),
                    RegisterWorkflowRequest.class);
            received.add(request);
            byte[] response = MAPPER.writeValueAsString(new RegisterWorkflowResponse(UUID.randomUUID(),
                    request.workflowName(), 1, true, request.cronExpression(), false, null, true)).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        controlPlane.start();
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
