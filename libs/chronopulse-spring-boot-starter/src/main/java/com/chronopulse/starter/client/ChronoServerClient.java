package com.chronopulse.starter.client;

import com.chronopulse.api.RegisterWorkflowRequest;
import com.chronopulse.api.RegisterWorkflowResponse;
import com.chronopulse.api.TaskCallbackRequest;
import com.chronopulse.api.TaskCallbackResponse;
import com.chronopulse.api.TaskHeartbeatRequest;
import com.chronopulse.api.TaskHeartbeatResponse;
import java.util.UUID;
import org.springframework.web.client.RestClient;

/** The calls this starter makes to the ChronoPulse control plane. */
public class ChronoServerClient {

    private final RestClient client;

    public ChronoServerClient(RestClient.Builder builder, String serverUrl) {
        this.client = builder.clone().baseUrl(serverUrl).build();
    }

    public RegisterWorkflowResponse register(RegisterWorkflowRequest request) {
        return client.post()
                .uri("/api/v1/workflows/register")
                .body(request)
                .retrieve()
                .body(RegisterWorkflowResponse.class);
    }

    /** Renews the lease of a step this service is still working on. 409 means the lease is gone. */
    public TaskHeartbeatResponse heartbeat(UUID taskId, long fencingToken) {
        return client.post()
                .uri("/api/v1/tasks/{taskId}/heartbeat", taskId)
                .body(new TaskHeartbeatRequest(fencingToken))
                .retrieve()
                .body(TaskHeartbeatResponse.class);
    }

    /** Reports the result of an asynchronously dispatched step. 409 means the result was too late. */
    public TaskCallbackResponse callback(UUID taskId, TaskCallbackRequest result) {
        return client.post()
                .uri("/api/v1/tasks/{taskId}/callback", taskId)
                .body(result)
                .retrieve()
                .body(TaskCallbackResponse.class);
    }
}
