package com.chronopulse.server.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.ChronoTopics;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.api.TelemetryEventType;
import com.chronopulse.server.support.IntegrationTest;
import com.chronopulse.server.support.TopicReader;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

class OutboxPublisherTest extends IntegrationTest {

    @Autowired
    OutboxPublisher publisher;

    @Autowired
    OutboxRepository outbox;

    @Autowired
    TelemetryPublisher telemetry;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JsonMapper mapper;

    @Test
    void publishesInInsertionOrderPerRun() {
        UUID runA = UUID.randomUUID();
        UUID runB = UUID.randomUUID();
        for (int i = 1; i <= 10; i++) { // interleaved across two runs
            emit(runA, "a-" + i);
            emit(runB, "b-" + i);
        }

        assertThat(publisher.publishBatch()).isEqualTo(20);
        assertThat(outbox.backlog()).isZero();

        try (TopicReader reader = new TopicReader(kafka.getBootstrapServers(), ChronoTopics.TELEMETRY_EVENTS)) {
            List<ConsumerRecord<String, String>> records = reader.readKeyUntil(runA.toString(), r -> r.size() == 10,
                    Duration.ofSeconds(20));
            assertThat(records).extracting(r -> mapper.readValue(r.value(), TelemetryEvent.class).stepKey())
                    .containsExactly("a-1", "a-2", "a-3", "a-4", "a-5", "a-6", "a-7", "a-8", "a-9", "a-10");
        }
    }

    @Test
    void whileKafkaIsDownEventsWaitInTheOutboxAndNothingIsLost() {
        UUID run = UUID.randomUUID();
        for (int i = 1; i <= 5; i++) {
            emit(run, "step-" + i);
        }
        DefaultKafkaProducerFactory<String, String> unreachable = deadKafka();
        try {
            OutboxPublisher cutOff = new OutboxPublisher(outbox, new KafkaTemplate<>(unreachable), tx, 200,
                    Duration.ofSeconds(3), Duration.ofDays(1));

            assertThat(cutOff.publishBatch()).isZero();
            assertThat(outbox.backlog()).as("the failed batch rolled back").isEqualTo(5);
        } finally {
            unreachable.destroy();
        }

        assertThat(publisher.publishBatch()).as("Kafka is back").isEqualTo(5);
        try (TopicReader reader = new TopicReader(kafka.getBootstrapServers(), ChronoTopics.TELEMETRY_EVENTS)) {
            assertThat(reader.readKeyUntil(run.toString(), r -> r.size() == 5, Duration.ofSeconds(20)))
                    .extracting(r -> mapper.readValue(r.value(), TelemetryEvent.class).stepKey())
                    .containsExactly("step-1", "step-2", "step-3", "step-4", "step-5");
        }
    }

    private void emit(UUID runId, String stepKey) {
        tx.executeWithoutResult(status -> telemetry.emit(Events.task(TelemetryEventType.TASK_LEASED, "wf", runId,
                UUID.randomUUID(), stepKey, 1, null, "w", "LEASED", null, null)));
    }

    /** A producer pointed at a port nothing listens on, failing fast. */
    private static DefaultKafkaProducerFactory<String, String> deadKafka() {
        return new DefaultKafkaProducerFactory<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "127.0.0.1:1",
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 1_000));
    }
}
