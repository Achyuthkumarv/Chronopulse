package com.chronopulse.server.dispatch;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.server.domain.TaskExecution;

/**
 * Strategy for handing a leased task to the service that owns it, one implementation per
 * {@link ExecutionMode}.
 *
 * <p>Implementations must never throw: every outcome, including timeouts and unreachable services,
 * is reported as a {@link DispatchResult} so the caller has exactly one path to handle.
 */
public interface TaskDispatcher {

    boolean supports(ExecutionMode mode);

    DispatchResult dispatch(TaskExecution task, TaskDispatchRequest request);
}
