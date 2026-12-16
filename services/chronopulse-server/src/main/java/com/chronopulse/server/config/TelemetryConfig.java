package com.chronopulse.server.config;

import com.chronopulse.api.ChronoTopics;
import com.chronopulse.server.telemetry.OutboxPublisher;
import com.chronopulse.server.telemetry.OutboxRepository;
import java.time.Duration;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.transaction.support.TransactionTemplate;

/** Telemetry topics and the outbox publisher. */
@Configuration(proxyBeanMethods = false)
class TelemetryConfig {

    /**
     * Created by Spring Kafka's KafkaAdmin at startup if missing. Six partitions allow up to six
     * consumers in one group; the run-id key keeps each run's events on one partition, in order.
     */
    @Bean
    NewTopic telemetryEventsTopic() {
        return TopicBuilder.name(ChronoTopics.TELEMETRY_EVENTS)
                .partitions(6)
                .replicas(1)
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(Duration.ofDays(7).toMillis()))
                .build();
    }

    @Bean
    @ConditionalOnBooleanProperty(name = "chronopulse.telemetry.enabled", matchIfMissing = true)
    OutboxPublisher outboxPublisher(OutboxRepository outbox, KafkaOperations<String, String> kafka,
                                    TransactionTemplate tx, ChronoProperties properties) {
        ChronoProperties.Telemetry telemetry = properties.telemetry();
        return new OutboxPublisher(outbox, kafka, tx, telemetry.batchSize(), Duration.ofSeconds(15),
                Duration.ofHours(telemetry.retentionHours()));
    }
}
