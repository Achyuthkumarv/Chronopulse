package com.chronopulse.server.support;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.server.dispatch.DispatchResult;
import com.chronopulse.server.dispatch.TaskDispatcher;
import com.chronopulse.server.domain.TaskExecution;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.springframework.core.Ordered;

/**
 * A dispatcher tests can switch on and script. Off by default, so the real dispatchers handle
 * everything; when on, it outranks them ({@link Ordered#HIGHEST_PRECEDENCE}) for every mode.
 * It lives in the shared test context, so using it does not cost a new Spring context.
 */
public class FakeDispatcher implements TaskDispatcher, Ordered {

    public record Call(TaskDispatchRequest request, boolean onVirtualThread) {
    }

    private volatile Function<TaskDispatchRequest, DispatchResult> behaviour;
    private final List<Call> calls = new CopyOnWriteArrayList<>();

    public void respondWith(Function<TaskDispatchRequest, DispatchResult> behaviour) {
        this.behaviour = behaviour;
    }

    public void reset() {
        behaviour = null;
        calls.clear();
    }

    public List<Call> calls() {
        return List.copyOf(calls);
    }

    public List<TaskDispatchRequest> requests() {
        return calls.stream().map(Call::request).toList();
    }

    @Override
    public boolean supports(ExecutionMode mode) {
        return behaviour != null;
    }

    @Override
    public DispatchResult dispatch(TaskExecution task, TaskDispatchRequest request) {
        calls.add(new Call(request, Thread.currentThread().isVirtual()));
        return behaviour.apply(request);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
