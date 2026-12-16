package com.chronopulse.telemetry.consumer;

import com.chronopulse.api.ChronoTopics;
import com.chronopulse.api.TelemetryEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads {@code job.telemetry.events}. The offset is committed only after the event was processed
 * and its transaction committed; a crash in between means the event comes again, and the processor
 * recognises it by id.
 */
@Component
public class TelemetryEventConsumer {

    private final EventProcessor processor;
    private final JsonMapper mapper;

    public TelemetryEventConsumer(EventProcessor processor, JsonMapper mapper) {
        this.processor = processor;
        this.mapper = mapper;
    }

    @KafkaListener(topics = ChronoTopics.TELEMETRY_EVENTS)
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment ack) {
        processor.process(mapper.readValue(record.value(), TelemetryEvent.class));
        ack.acknowledge();
    }
}
