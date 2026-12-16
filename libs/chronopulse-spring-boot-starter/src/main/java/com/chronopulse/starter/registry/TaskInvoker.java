package com.chronopulse.starter.registry;

import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.api.TaskDispatchResponse;
import com.chronopulse.starter.TaskContext;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs one {@code @ChronoTask} method for a dispatch and turns whatever happened into a
 * {@link TaskDispatchResponse}. Shared by the HTTP endpoint and the Kafka listener, so both
 * delivery modes treat return values and exceptions identically.
 */
public class TaskInvoker {

    private final JsonMapper mapper;

    public TaskInvoker(JsonMapper mapper) {
        this.mapper = mapper;
    }

    public TaskDispatchResponse invoke(TaskHandler handler, TaskDispatchRequest dispatch) {
        try {
            return TaskDispatchResponse.ok(toOutput(handler.invoke(new TaskContext(dispatch, mapper))));
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return TaskDispatchResponse.failed(cause.getMessage() != null ? cause.getMessage() : cause.getClass().getName(),
                    stackTrace(cause));
        } catch (IllegalAccessException e) {
            return TaskDispatchResponse.failed("Cannot call " + handler.describe() + ": " + e.getMessage(), stackTrace(e));
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toOutput(Object result) {
        if (result == null) {
            return Map.of();
        }
        if (result instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        Object converted = mapper.convertValue(result, Object.class);
        return converted instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of("value", converted);
    }

    private static String stackTrace(Throwable t) {
        StringWriter out = new StringWriter();
        t.printStackTrace(new PrintWriter(out));
        return out.toString();
    }
}
