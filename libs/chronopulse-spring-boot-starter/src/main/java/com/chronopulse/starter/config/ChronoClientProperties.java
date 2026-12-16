package com.chronopulse.starter.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code chronopulse.client.*} settings. Three are required: where the server is, where the server
 * can reach this service, and the shared signing secret.
 *
 * @param enabled             switch the whole client off
 * @param serverUrl           the ChronoPulse control plane, e.g. {@code http://chronopulse:8080} (required)
 * @param serviceName         owner name sent at registration; defaults to {@code spring.application.name}
 * @param callbackBaseUrl     how the server reaches this service, e.g. {@code http://billing:8081} (required)
 * @param hmacSecret          verifies that dispatches come from the server (required)
 * @param executePath         path of the execute endpoint
 * @param registerOnStartup   register the workflows once the application is ready
 * @param registrationRetryMs pause between registration attempts while the server is unreachable
 * @param kafka               settings for KAFKA_COMMAND steps
 */
@ConfigurationProperties("chronopulse.client")
public record ChronoClientProperties(
        @DefaultValue("true") boolean enabled,
        String serverUrl,
        String serviceName,
        String callbackBaseUrl,
        String hmacSecret,
        @DefaultValue("/chronopulse/execute") String executePath,
        @DefaultValue("true") boolean registerOnStartup,
        @DefaultValue("5000") long registrationRetryMs,
        @DefaultValue Kafka kafka) {

    /**
     * @param commandTopic topic the server publishes this service's KAFKA_COMMAND steps to
     * @param heartbeatMs  lease renewal interval while such a step runs; well under the server's lease
     */
    public record Kafka(String commandTopic, @DefaultValue("10000") long heartbeatMs) {
    }
}
