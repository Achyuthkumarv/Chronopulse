package com.chronopulse.starter.web;

import com.chronopulse.api.ChronoHeaders;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.api.TaskDispatchResponse;
import com.chronopulse.starter.registry.ChronoTaskRegistry;
import com.chronopulse.starter.registry.TaskHandler;
import com.chronopulse.starter.registry.TaskInvoker;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * The endpoint the server dispatches HTTP_CALLBACK steps to (spec 3.1 ChronoExecutionEndpoint).
 *
 * <p>A functional route rather than a {@code @RestController}: an auto-configuration should not rely
 * on component scanning of the user's application, and a {@code RouterFunction} bean is picked up by
 * Spring MVC wherever it is declared.
 *
 * <p>Protocol: 401 for a missing or wrong signature, 404 when no {@code @ChronoTask} matches the
 * workflow and step, otherwise 200 whose {@code success} says whether the step itself succeeded.
 */
public class ChronoExecutionEndpoint {

    private static final Logger log = LoggerFactory.getLogger(ChronoExecutionEndpoint.class);

    private final ChronoTaskRegistry registry;
    private final HmacRequestVerifier verifier;
    private final TaskInvoker invoker;
    private final JsonMapper mapper;

    public ChronoExecutionEndpoint(ChronoTaskRegistry registry, HmacRequestVerifier verifier, TaskInvoker invoker,
                                   JsonMapper mapper) {
        this.registry = registry;
        this.verifier = verifier;
        this.invoker = invoker;
        this.mapper = mapper;
    }

    public RouterFunction<ServerResponse> routes(String path) {
        return RouterFunctions.route().POST(path, this::handle).build();
    }

    ServerResponse handle(ServerRequest request) throws Exception {
        byte[] body = request.body(byte[].class); // raw bytes: the signature covers exactly these
        if (!verifier.verify(request.headers().firstHeader(ChronoHeaders.TIMESTAMP), body,
                request.headers().firstHeader(ChronoHeaders.SIGNATURE))) {
            log.warn("Rejected a dispatch with a missing or invalid signature");
            return ServerResponse.status(HttpStatus.UNAUTHORIZED).build();
        }
        TaskDispatchRequest dispatch = mapper.readValue(body, TaskDispatchRequest.class);
        Optional<TaskHandler> handler = registry.find(dispatch.workflowName(), dispatch.stepKey());
        if (handler.isEmpty()) {
            return json(HttpStatus.NOT_FOUND, TaskDispatchResponse.failed(
                    "No @ChronoTask for workflow '%s' step '%s'".formatted(dispatch.workflowName(), dispatch.stepKey()), null));
        }

        MDC.put("runId", String.valueOf(dispatch.workflowRunId()));
        MDC.put("taskId", String.valueOf(dispatch.taskId()));
        MDC.put("stepKey", dispatch.stepKey());
        try {
            TaskDispatchResponse response = invoker.invoke(handler.get(), dispatch);
            log.info("{}/{} {} (run {}, token {})", dispatch.workflowName(), dispatch.stepKey(),
                    response.success() ? "ok" : "failed: " + response.errorMessage(), dispatch.workflowRunId(),
                    dispatch.fencingToken());
            return json(HttpStatus.OK, response);
        } finally {
            MDC.clear();
        }
    }

    private static ServerResponse json(HttpStatus status, TaskDispatchResponse body) {
        return ServerResponse.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
