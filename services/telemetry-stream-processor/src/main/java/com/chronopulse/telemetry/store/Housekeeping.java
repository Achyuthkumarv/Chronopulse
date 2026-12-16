package com.chronopulse.telemetry.store;

import com.chronopulse.telemetry.config.TelemetryProperties;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes rows past their retention, once an hour, so no table grows for ever. */
@Component
public class Housekeeping {

    private static final Logger log = LoggerFactory.getLogger(Housekeeping.class);

    private final TelemetryStore store;
    private final Duration eventRetention;
    private final Duration retention;

    Housekeeping(TelemetryStore store, TelemetryProperties properties) {
        this.store = store;
        this.eventRetention = Duration.ofDays(properties.eventRetentionDays());
        this.retention = Duration.ofDays(properties.retentionDays());
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
    public void deleteExpired() {
        Instant now = Instant.now();
        int events = store.deleteEventsBefore(now.minus(eventRetention));
        int alerts = store.deleteAlertsBefore(now.minus(retention));
        int minutes = store.deleteMetricsBefore(now.minus(retention));
        if (events + alerts + minutes > 0) {
            log.info("Housekeeping deleted {} events, {} alerts and {} metric minutes", events, alerts, minutes);
        }
    }
}
