package com.chronopulse.telemetry.consumer;

import com.chronopulse.api.AnomalyAlert;
import com.chronopulse.api.ChronoTopics;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.telemetry.detector.SlidingWindowAnomalyDetector;
import com.chronopulse.telemetry.store.TelemetryStore;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Applies one telemetry event, exactly once in effect: the event is written to the execution log in
 * the same transaction as the metrics it changes, so a redelivered event finds its id already there
 * and is skipped. Kafka gives at-least-once delivery; the log's primary key turns it into
 * exactly-once processing.
 *
 * <p>The detector's counts live in memory, outside the transaction. If the transaction rolls back
 * (an alert could not be published, or the commit failed), the event is taken back out of the
 * detector, so its redelivery is counted once.
 */
@Service
public class EventProcessor {

    private static final Logger log = LoggerFactory.getLogger(EventProcessor.class);

    private final TelemetryStore store;
    private final SlidingWindowAnomalyDetector detector;
    private final KafkaOperations<String, String> kafka;
    private final JsonMapper mapper;

    public EventProcessor(TelemetryStore store, SlidingWindowAnomalyDetector detector,
                          KafkaOperations<String, String> kafka, JsonMapper mapper) {
        this.store = store;
        this.detector = detector;
        this.kafka = kafka;
        this.mapper = mapper;
    }

    /**
     * @return the alert this event raised, if any
     */
    @Transactional
    public Optional<AnomalyAlert> process(TelemetryEvent event) {
        if (!store.recordEvent(event)) {
            log.debug("Skipping redelivered event {}", event.eventId());
            return Optional.empty();
        }
        if (event.eventType().endsAttempt()) {
            store.recordAttempt(event);
        }
        Optional<AnomalyAlert> alert = detector.onEvent(event);
        undoOnRollback(event);
        alert.ifPresent(this::raise);
        return alert;
    }

    private void undoOnRollback(TelemetryEvent event) {
        if (!event.eventType().endsAttempt() || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    detector.undo(event);
                }
            }
        });
    }

    /**
     * Stores the alert and publishes it before the transaction commits. If publishing fails, the
     * event is rolled back and redelivered; if the commit fails after publishing, the alert can be
     * published twice. Downstream (the RCA engine) groups alerts into incidents, so a duplicate alert
     * is harmless, whereas a lost one is not.
     */
    private void raise(AnomalyAlert alert) {
        String json = mapper.writeValueAsString(alert);
        store.saveAlert(alert, json);
        try {
            kafka.send(ChronoTopics.ANOMALY_ALERTS, alert.workflowName() + ":" + alert.stepKey(), json)
                    .get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing an alert", e);
        } catch (Exception e) {
            throw new IllegalStateException("Could not publish alert " + alert.alertId(), e);
        }
        log.warn("ALERT {} for {}/{}: {} of {} attempts failed in the last {} s", alert.type(), alert.workflowName(),
                alert.stepKey(), alert.failures(), alert.attempts(), alert.windowSeconds());
    }
}
