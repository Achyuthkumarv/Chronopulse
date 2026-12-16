package com.chronopulse.starter.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.env.Environment;

/** {@link ChronoClientProperties} after checking the required ones and filling in derived defaults. */
public record ChronoClientSettings(
        String serverUrl,
        String serviceName,
        String callbackBaseUrl,
        String hmacSecret,
        String executePath,
        boolean registerOnStartup,
        Duration registrationRetry,
        String kafkaCommandTopic,
        Duration kafkaHeartbeat) {

    static ChronoClientSettings from(ChronoClientProperties properties, Environment environment) {
        List<String> missing = new ArrayList<>();
        if (isBlank(properties.serverUrl())) {
            missing.add("chronopulse.client.server-url");
        }
        if (isBlank(properties.callbackBaseUrl())) {
            missing.add("chronopulse.client.callback-base-url");
        }
        if (isBlank(properties.hmacSecret())) {
            missing.add("chronopulse.client.hmac-secret");
        }
        String serviceName = !isBlank(properties.serviceName())
                ? properties.serviceName()
                : environment.getProperty("spring.application.name");
        if (isBlank(serviceName)) {
            missing.add("chronopulse.client.service-name (or spring.application.name)");
        }
        if (!missing.isEmpty()) {
            throw new MissingChronoPropertyException(missing);
        }
        String topic = isBlank(properties.kafka().commandTopic()) ? null : properties.kafka().commandTopic().trim();
        return new ChronoClientSettings(properties.serverUrl(), serviceName, properties.callbackBaseUrl(),
                properties.hmacSecret(), properties.executePath(), properties.registerOnStartup(),
                Duration.ofMillis(properties.registrationRetryMs()), topic,
                Duration.ofMillis(properties.kafka().heartbeatMs()));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
