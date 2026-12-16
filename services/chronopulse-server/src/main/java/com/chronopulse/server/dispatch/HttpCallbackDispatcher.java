package com.chronopulse.server.dispatch;

import com.chronopulse.api.ChronoHeaders;
import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.HmacSignature;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.api.TaskDispatchResponse;
import com.chronopulse.server.domain.TaskExecution;
import com.chronopulse.server.util.Text;
import com.chronopulse.server.util.Throwables;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;

/**
 * Dispatches HTTP_CALLBACK steps as a signed, synchronous POST (spec 2.2 step 3).
 *
 * <p>Uses the JDK {@link HttpClient} rather than Spring's RestClient because every task carries its
 * own {@code timeout_ms}, and the JDK client takes a timeout per request (PLAN.md decision D6). The
 * call blocks, which is fine: it runs on a virtual thread, and a blocked virtual thread costs a few
 * hundred bytes, not an OS thread.
 *
 * <p>Result protocol (gap G11): HTTP 200 with a {@link TaskDispatchResponse} means the handler ran
 * and reports success or failure itself. Any other status, a timeout or a connection error is a
 * failed attempt.
 */
public class HttpCallbackDispatcher implements TaskDispatcher, AutoCloseable {

    private static final int MAX_ERROR_BODY_CHARS = 2_000;

    private final HttpClient client;
    private final JsonMapper mapper;
    private final String hmacSecret;
    private final Clock clock;

    public HttpCallbackDispatcher(JsonMapper mapper, String hmacSecret, Duration connectTimeout, Clock clock) {
        this.mapper = mapper;
        this.hmacSecret = Objects.requireNonNull(hmacSecret, "hmacSecret");
        this.clock = clock;
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public boolean supports(ExecutionMode mode) {
        return mode == ExecutionMode.HTTP_CALLBACK;
    }

    @Override
    public DispatchResult dispatch(TaskExecution task, TaskDispatchRequest request) {
        long started = System.nanoTime();
        String target = task.targetEndpoint();
        try {
            byte[] body = mapper.writeValueAsBytes(request); // sign exactly the bytes that are sent
            long timestamp = clock.instant().getEpochSecond();
            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(target))
                    .timeout(Duration.ofMillis(task.timeoutMs()))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header(ChronoHeaders.TIMESTAMP, Long.toString(timestamp))
                    .header(ChronoHeaders.SIGNATURE, HmacSignature.sign(hmacSecret, timestamp, body))
                    .header(ChronoHeaders.TASK_ID, task.id().toString())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();

            HttpResponse<byte[]> response = client.send(httpRequest, HttpResponse.BodyHandlers.ofByteArray());
            long ms = elapsedMs(started);
            if (response.statusCode() != 200) {
                String responseBody = new String(response.body(), StandardCharsets.UTF_8);
                return DispatchResult.failed("HTTP %d from %s: %s".formatted(response.statusCode(), target,
                        Text.truncate(responseBody, MAX_ERROR_BODY_CHARS)), null, ms);
            }
            TaskDispatchResponse result = mapper.readValue(response.body(), TaskDispatchResponse.class);
            if (result.success()) {
                return DispatchResult.succeeded(
                        mapper.writeValueAsString(result.output() == null ? Map.of() : result.output()), ms);
            }
            return DispatchResult.failed(
                    result.errorMessage() == null ? "Step reported failure without a message" : result.errorMessage(),
                    result.stackTrace(), ms);
        } catch (HttpConnectTimeoutException e) {
            return DispatchResult.failed("Could not connect to %s: connect timed out".formatted(target),
                    Throwables.stackTrace(e), elapsedMs(started));
        } catch (HttpTimeoutException e) {
            return DispatchResult.failed("No response from %s within %d ms".formatted(target, task.timeoutMs()),
                    Throwables.stackTrace(e), elapsedMs(started));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DispatchResult.failed("Interrupted while calling " + target, null, elapsedMs(started));
        } catch (IOException | RuntimeException e) {
            return DispatchResult.failed("%s calling %s: %s".formatted(e.getClass().getSimpleName(), target,
                    Throwables.message(e)), Throwables.stackTrace(e), elapsedMs(started));
        }
    }

    @Override
    public void close() {
        client.close();
    }

    private static long elapsedMs(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos).toMillis();
    }
}
