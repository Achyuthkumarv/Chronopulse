package com.chronopulse.api;

/** How the server hands a leased task to the service that owns it. */
public enum ExecutionMode {

    /** Signed, synchronous HTTP POST to the step's target endpoint. The response carries the result. */
    HTTP_CALLBACK,

    /** Command published to a Kafka topic. The owning service reports the result through the callback API. */
    KAFKA_COMMAND
}
