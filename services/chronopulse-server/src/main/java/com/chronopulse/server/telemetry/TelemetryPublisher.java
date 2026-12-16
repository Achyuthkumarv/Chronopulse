package com.chronopulse.server.telemetry;

import com.chronopulse.api.ChronoTopics;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.server.config.ChronoProperties;
import com.chronopulse.server.json.JsonCodec;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records telemetry events in the outbox (spec 3.1 TelemetryPublisher).
 *
 * <p>{@link Propagation#MANDATORY} makes "emit outside a transaction" fail loudly. Writing the event
 * in the caller's transaction is the whole point: if the state change rolls back, so does its event,
 * and if it commits, the event is guaranteed to reach Kafka eventually. Publishing straight to Kafka
 * after commit would silently lose events whenever Kafka is down or the process dies in between.
 */
@Component
public class TelemetryPublisher {

    private final OutboxRepository outbox;
    private final JsonCodec json;
    private final boolean enabled;

    public TelemetryPublisher(OutboxRepository outbox, JsonCodec json, ChronoProperties properties) {
        this.outbox = outbox;
        this.json = json;
        this.enabled = properties.telemetry().enabled();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void emit(TelemetryEvent event) {
        if (enabled) {
            outbox.append(ChronoTopics.TELEMETRY_EVENTS, event.workflowRunId().toString(), event.eventType().name(),
                    json.write(event));
        }
    }
}
