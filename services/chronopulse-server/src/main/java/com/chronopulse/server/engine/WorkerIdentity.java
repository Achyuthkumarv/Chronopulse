package com.chronopulse.server.engine;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.UUID;

/** The name this instance writes into {@code worker_id} when it leases tasks. */
public record WorkerIdentity(String id) {

    private static final int MAX_LENGTH = 128; // task_executions.worker_id

    public static WorkerIdentity from(String configured) {
        if (configured != null && !configured.isBlank()) {
            return new WorkerIdentity(cap(configured.trim()));
        }
        String host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) {
            try {
                host = InetAddress.getLocalHost().getHostName();
            } catch (UnknownHostException e) {
                host = "worker";
            }
        }
        return new WorkerIdentity(cap(host + "-" + UUID.randomUUID().toString().substring(0, 8)));
    }

    private static String cap(String value) {
        return value.length() <= MAX_LENGTH ? value : value.substring(value.length() - MAX_LENGTH);
    }
}
