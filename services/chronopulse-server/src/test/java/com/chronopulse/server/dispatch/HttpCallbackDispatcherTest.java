package com.chronopulse.server.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.ChronoHeaders;
import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.HmacSignature;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.domain.TaskStatus;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import tools.jackson.databind.json.JsonMapper;

/** Every way an HTTP dispatch can end, against a real (JDK built-in) HTTP server. No Spring. */
class HttpCallbackDispatcherTest {

    private static final String SECRET = "test-secret";

    private interface Handler {
        void handle(HttpExchange exchange) throws Exception;
    }

    private HttpServer server;
    private volatile Handler handler;
    private HttpCallbackDispatcher dispatcher;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/execute", exchange -> {
            try {
                handler.handle(exchange);
            } catch (Exception e) {
                exchange.close();
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        dispatcher = new HttpCallbackDispatcher(JsonMapper.builder().build(), SECRET, Duration.ofSeconds(1),
                Clock.systemUTC());
    }

    @AfterEach
    void stop() {
        server.stop(0);
        dispatcher.close();
    }

    @Test
    void signsTheExactBytesItSends() throws Exception {
        AtomicBoolean signatureValid = new AtomicBoolean();
        handler = exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            signatureValid.set(HmacSignature.verify(SECRET,
                    exchange.getRequestHeaders().getFirst(ChronoHeaders.TIMESTAMP), body,
                    exchange.getRequestHeaders().getFirst(ChronoHeaders.SIGNATURE),
                    Duration.ofMinutes(1), Instant.now()));
            respond(exchange, 200, "{\"success\": true, \"output\": {}}");
        };

        DispatchResult result = dispatcher.dispatch(task(url(), 2_000), request());

        assertThat(result.success()).isTrue();
        assertThat(signatureValid).isTrue();
    }

    @Test
    void successCarriesTheStepsOutput() throws Exception {
        handler = exchange -> respond(exchange, 200, "{\"success\": true, \"output\": {\"rows\": 3}}");

        DispatchResult result = dispatcher.dispatch(task(url(), 2_000), request());

        assertThat(result.success()).isTrue();
        JSONAssert.assertEquals("{\"rows\": 3}", result.outputJson(), true);
    }

    @Test
    void aStepFailureCarriesTheClientsMessageAndStackTrace() {
        handler = exchange -> respond(exchange, 200,
                "{\"success\": false, \"errorMessage\": \"ledger down\", \"stackTrace\": \"at Ledger.call\"}");

        DispatchResult result = dispatcher.dispatch(task(url(), 2_000), request());

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).isEqualTo("ledger down");
        assertThat(result.stackTrace()).isEqualTo("at Ledger.call");
    }

    @Test
    void aNon200StatusIsAFailedAttempt() {
        handler = exchange -> respond(exchange, 500, "database is on fire");

        DispatchResult result = dispatcher.dispatch(task(url(), 2_000), request());

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).startsWith("HTTP 500 from").contains("database is on fire");
    }

    @Test
    void theTasksOwnTimeoutBoundsTheCall() {
        handler = exchange -> {
            Thread.sleep(3_000);
            respond(exchange, 200, "{\"success\": true}");
        };

        DispatchResult result = dispatcher.dispatch(task(url(), 300), request());

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("within 300 ms");
        assertThat(result.durationMs()).isBetween(250L, 1_500L);
    }

    @Test
    void anUnreachableServiceIsAFailedAttemptNotAnException() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        DispatchResult result = dispatcher.dispatch(task("http://127.0.0.1:" + closedPort + "/execute", 2_000), request());

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).startsWith("ConnectException calling");
        assertThat(result.stackTrace()).contains("ConnectException");
    }

    @Test
    void anUnparseableResponseIsAFailedAttempt() {
        handler = exchange -> respond(exchange, 200, "<html>not json</html>");

        DispatchResult result = dispatcher.dispatch(task(url(), 2_000), request());

        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("calling");
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/execute";
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static TaskExecution task(String target, int timeoutMs) {
        Instant now = Instant.now();
        return new TaskExecution(UUID.randomUUID(), UUID.randomUUID(), "extract", ExecutionMode.HTTP_CALLBACK,
                target, List.of(), "{}", null, TaskStatus.LEASED, 1, 3, timeoutMs, now, "worker-1",
                now.plusSeconds(30), 1, null, null, now, null);
    }

    private static TaskDispatchRequest request() {
        return new TaskDispatchRequest(UUID.randomUUID(), UUID.randomUUID(), "etl", "extract", 1,
                Map.of("date", "2026-11-23"), Map.of());
    }
}
