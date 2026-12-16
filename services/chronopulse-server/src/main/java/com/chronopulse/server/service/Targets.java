package com.chronopulse.server.service;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.StepSpec;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;

/** Rules for where a step is dispatched to. */
public final class Targets {

    private static final int MAX_TARGET_LENGTH = 256; // task_executions.target_endpoint

    private Targets() {
    }

    /**
     * The endpoint stored on each task: absolute URLs and Kafka topics as given, relative HTTP paths
     * appended to the workflow's callback base URL.
     */
    public static String resolve(String callbackBaseUrl, StepSpec step) {
        String target = step.targetEndpoint();
        if (step.executionMode() != ExecutionMode.HTTP_CALLBACK || isAbsolute(target)) {
            return target;
        }
        String base = callbackBaseUrl.endsWith("/")
                ? callbackBaseUrl.substring(0, callbackBaseUrl.length() - 1)
                : callbackBaseUrl;
        return base + target;
    }

    public static Optional<String> problem(String callbackBaseUrl, StepSpec step) {
        String target = step.targetEndpoint();
        String key = step.stepKey();
        if (step.executionMode() == ExecutionMode.KAFKA_COMMAND) {
            return target != null && target.matches("[A-Za-z0-9._-]{1,249}")
                    ? Optional.empty()
                    : Optional.of("step '%s': KAFKA_COMMAND needs targetEndpoint set to a topic name".formatted(key));
        }
        if (isAbsolute(target)) {
            return isHttpUrl(target)
                    ? Optional.empty()
                    : Optional.of("step '%s': targetEndpoint '%s' is not a valid URL".formatted(key, target));
        }
        if (!target.startsWith("/")) {
            return Optional.of("step '%s': targetEndpoint must be an http(s) URL or a path starting with '/'".formatted(key));
        }
        if (callbackBaseUrl == null) {
            return Optional.of("step '%s': relative targetEndpoint '%s' needs a callbackBaseUrl".formatted(key, target));
        }
        if (resolve(callbackBaseUrl, step).length() > MAX_TARGET_LENGTH) {
            return Optional.of("step '%s': resolved endpoint is longer than %d characters".formatted(key, MAX_TARGET_LENGTH));
        }
        return Optional.empty();
    }

    public static boolean isHttpUrl(String value) {
        try {
            URI uri = new URI(value);
            return ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static boolean isAbsolute(String target) {
        return target.startsWith("http://") || target.startsWith("https://");
    }
}
