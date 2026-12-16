package com.chronopulse.telemetry.config;

import com.chronopulse.api.ChronoTopics;
import com.chronopulse.telemetry.detector.SlidingWindowAnomalyDetector;
import com.chronopulse.telemetry.store.TelemetryStore;
import java.time.Instant;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
public class KafkaConfig {

    /** This service publishes alerts, so it owns their topic. */
    @Bean
    NewTopic anomalyAlertsTopic() {
        return TopicBuilder.name(ChronoTopics.ANOMALY_ALERTS).partitions(3).replicas(1).build();
    }

    /**
     * A failing event is retried three times, a second apart, then logged and skipped so one bad
     * event cannot stall its partition. Unparseable JSON is skipped at once: retrying cannot fix it.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler() {
        DefaultErrorHandler handler = new DefaultErrorHandler(new FixedBackOff(1_000L, 3));
        handler.addNotRetryableExceptions(JacksonException.class);
        return handler;
    }

    /**
     * The detector, warmed up from the database before the listener starts, so a restart does not
     * forget the failures of the last window nor the cooldowns of recent alerts.
     */
    @Bean
    SlidingWindowAnomalyDetector anomalyDetector(TelemetryProperties properties, TelemetryStore store) {
        return restoredDetector(properties.detector(), store, Instant.now());
    }

    public static SlidingWindowAnomalyDetector restoredDetector(TelemetryProperties.Detector settings,
                                                                TelemetryStore store, Instant now) {
        SlidingWindowAnomalyDetector detector = new SlidingWindowAnomalyDetector(settings);
        detector.warmUp(store.attemptEndingsSince(now.minusSeconds(settings.windowSeconds())),
                store.lastRateAlertsSince(now.minusSeconds(settings.cooldownSeconds())));
        return detector;
    }
}
