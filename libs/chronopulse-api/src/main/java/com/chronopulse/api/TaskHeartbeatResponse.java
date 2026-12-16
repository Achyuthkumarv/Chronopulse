package com.chronopulse.api;

import java.time.Instant;
import java.util.UUID;

/** The lease's new expiry after a heartbeat. */
public record TaskHeartbeatResponse(UUID taskId, Instant leaseExpiresAt) {
}
