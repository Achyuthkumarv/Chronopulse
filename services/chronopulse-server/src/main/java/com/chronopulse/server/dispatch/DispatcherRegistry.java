package com.chronopulse.server.dispatch;

import com.chronopulse.api.ExecutionMode;
import java.util.List;
import org.springframework.stereotype.Component;

/** Picks the dispatcher for a task's execution mode. Dispatchers are consulted in {@code @Order}. */
@Component
public class DispatcherRegistry {

    private final List<TaskDispatcher> dispatchers;

    public DispatcherRegistry(List<TaskDispatcher> dispatchers) {
        this.dispatchers = List.copyOf(dispatchers);
    }

    public TaskDispatcher forMode(ExecutionMode mode) {
        return dispatchers.stream()
                .filter(dispatcher -> dispatcher.supports(mode))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No dispatcher supports " + mode));
    }
}
