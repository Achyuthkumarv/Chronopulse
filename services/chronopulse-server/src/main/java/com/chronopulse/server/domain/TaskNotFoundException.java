package com.chronopulse.server.domain;

import java.util.UUID;

/** No task with the given id exists. */
public class TaskNotFoundException extends RuntimeException {

    public TaskNotFoundException(UUID taskId) {
        super("Task " + taskId + " does not exist");
    }
}
