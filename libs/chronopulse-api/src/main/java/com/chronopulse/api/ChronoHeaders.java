package com.chronopulse.api;

/** HTTP headers on every dispatch from the server to a client. */
public final class ChronoHeaders {

    /** Hex HMAC-SHA256 of {@code timestamp + "." + body}, see {@link HmacSignature}. */
    public static final String SIGNATURE = "X-ChronoPulse-Signature";

    /** Unix epoch seconds when the request was signed; bounds how long a captured request can be replayed. */
    public static final String TIMESTAMP = "X-ChronoPulse-Timestamp";

    /** The task id, duplicated from the body for logs and proxies. */
    public static final String TASK_ID = "X-ChronoPulse-Task-Id";

    private ChronoHeaders() {
    }
}
