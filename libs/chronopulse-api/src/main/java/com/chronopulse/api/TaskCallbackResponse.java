package com.chronopulse.api;

import java.util.UUID;

/**
 * What the server did with a callback.
 *
 * @param outcome COMPLETED, RETRY_SCHEDULED or DEAD_LETTERED
 */
public record TaskCallbackResponse(UUID taskId, String outcome) {
}
