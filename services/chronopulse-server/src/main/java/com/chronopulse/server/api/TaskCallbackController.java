package com.chronopulse.server.api;

import com.chronopulse.api.TaskCallbackRequest;
import com.chronopulse.api.TaskCallbackResponse;
import com.chronopulse.api.TaskHeartbeatRequest;
import com.chronopulse.api.TaskHeartbeatResponse;
import com.chronopulse.server.dag.DagProgressionService;
import com.chronopulse.server.dag.FailureOutcome;
import com.chronopulse.server.engine.LeaseHeartbeatManager;
import com.chronopulse.server.json.JsonCodec;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Task API for clients that run steps asynchronously (spec 3.5): renew a lease while working, and
 * report the result when done. Both are guarded by the fencing token from the dispatch, so a
 * client that lost its lease gets 409 and its result is ignored.
 */
@RestController
@RequestMapping("/api/v1/tasks")
public class TaskCallbackController {

    private final LeaseHeartbeatManager heartbeats;
    private final DagProgressionService dag;
    private final JsonCodec json;

    public TaskCallbackController(LeaseHeartbeatManager heartbeats, DagProgressionService dag, JsonCodec json) {
        this.heartbeats = heartbeats;
        this.dag = dag;
        this.json = json;
    }

    @PostMapping("/{taskId}/heartbeat")
    public TaskHeartbeatResponse heartbeat(@PathVariable UUID taskId, @RequestBody TaskHeartbeatRequest request) {
        return new TaskHeartbeatResponse(taskId, heartbeats.renew(taskId, request.fencingToken()));
    }

    @PostMapping("/{taskId}/callback")
    public TaskCallbackResponse callback(@PathVariable UUID taskId, @RequestBody TaskCallbackRequest request) {
        if (request.success()) {
            Map<String, Object> output = request.output() == null ? Map.of() : request.output();
            dag.completeTask(taskId, request.fencingToken(), json.write(output));
            return new TaskCallbackResponse(taskId, "COMPLETED");
        }
        FailureOutcome outcome = dag.failTask(taskId, request.fencingToken(),
                request.errorMessage() == null ? "Client reported failure without a message" : request.errorMessage(),
                request.stackTrace());
        return new TaskCallbackResponse(taskId, outcome.name());
    }
}
