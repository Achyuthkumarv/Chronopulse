package com.chronopulse.telemetry.store;

import com.chronopulse.api.AnomalyAlert;
import com.chronopulse.api.TelemetryEvent;
import com.chronopulse.api.TelemetryEventType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the stream processor's three tables: the execution log, per-minute metrics and alerts. */
@Repository
public class TelemetryStore {

    public record MinuteBucket(Instant minute, int attempts, int failures, int deadLetters, long durationSumMs,
                               long durationMaxMs) {
    }

    private final JdbcClient jdbc;

    public TelemetryStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** One row of a run's execution log. */
    public record LoggedEvent(UUID eventId, Instant occurredAt, String eventType, String stepKey, UUID taskId,
                              Integer attempt, String status, Long durationMs, String errorMessage) {
    }

    /**
     * Adds an event to the execution log. The insert is also the duplicate check: a redelivered
     * event hits the primary key and inserts nothing.
     *
     * @return true the first time an event id is seen, false for a redelivery
     */
    public boolean recordEvent(TelemetryEvent event) {
        return jdbc.sql("""
                        INSERT INTO execution_events (event_id, occurred_at, workflow_run_id, workflow_name, step_key,
                                                      task_id, event_type, attempt, status, duration_ms, error_message)
                        VALUES (:id, :at, :run, :workflow, :step, :task, :type, :attempt, :status, :duration, :error)
                        ON CONFLICT (event_id) DO NOTHING
                        """)
                .param("id", event.eventId())
                .param("at", event.timestamp().atOffset(ZoneOffset.UTC))
                .param("run", event.workflowRunId())
                .param("workflow", event.workflowName())
                .param("step", event.stepKey())
                .param("task", event.taskId())
                .param("type", event.eventType().name())
                .param("attempt", event.attempt())
                .param("status", event.status())
                .param("duration", event.durationMs())
                .param("error", event.errorMessage())
                .update() == 1;
    }

    /** A run's execution log, oldest first. */
    public List<LoggedEvent> eventsOfRun(UUID runId) {
        return jdbc.sql("""
                        SELECT event_id, occurred_at, event_type, step_key, task_id, attempt, status, duration_ms,
                               error_message
                        FROM execution_events WHERE workflow_run_id = :run
                        ORDER BY occurred_at, event_id
                        """)
                .param("run", runId)
                .query((rs, n) -> new LoggedEvent(rs.getObject("event_id", UUID.class), instant(rs, "occurred_at"),
                        rs.getString("event_type"), rs.getString("step_key"), rs.getObject("task_id", UUID.class),
                        (Integer) rs.getObject("attempt"), rs.getString("status"), (Long) rs.getObject("duration_ms"),
                        rs.getString("error_message")))
                .list();
    }

    /** Attempt-ending events since {@code since}, oldest first: what the detector replays at startup. */
    public List<TelemetryEvent> attemptEndingsSince(Instant since) {
        List<String> types = java.util.Arrays.stream(TelemetryEventType.values())
                .filter(TelemetryEventType::endsAttempt).map(Enum::name).toList();
        return jdbc.sql("""
                        SELECT * FROM execution_events
                        WHERE occurred_at > :since AND event_type IN (:types)
                        ORDER BY occurred_at
                        """)
                .param("since", since.atOffset(ZoneOffset.UTC))
                .param("types", types)
                .query((rs, n) -> new TelemetryEvent(rs.getObject("event_id", UUID.class),
                        TelemetryEventType.valueOf(rs.getString("event_type")), rs.getString("workflow_name"),
                        rs.getObject("workflow_run_id", UUID.class), rs.getObject("task_id", UUID.class),
                        rs.getString("step_key"), (Integer) rs.getObject("attempt"), (Long) rs.getObject("duration_ms"),
                        rs.getString("error_message"), null, null, rs.getString("status"), instant(rs, "occurred_at")))
                .list();
    }

    /**
     * Per step ({@code workflow:step}), the event time of its latest failure-rate alert since
     * {@code since}: what restores the detector's cooldowns at startup.
     */
    public Map<String, Instant> lastRateAlertsSince(Instant since) {
        Map<String, Instant> result = new HashMap<>();
        jdbc.sql("""
                        SELECT workflow_name, step_key,
                               MAX(CAST(payload -> 'sampleEvent' ->> 'timestamp' AS timestamptz)) AS last_at
                        FROM anomaly_alerts
                        WHERE alert_type = 'FAILURE_RATE_BREACH' AND created_at > :since
                        GROUP BY workflow_name, step_key
                        """)
                .param("since", since.atOffset(ZoneOffset.UTC))
                .query(rs -> {
                    result.put(rs.getString("workflow_name") + ":" + rs.getString("step_key"), instant(rs, "last_at"));
                });
        return result;
    }

    /** Adds one finished attempt to its step's minute bucket. */
    public void recordAttempt(TelemetryEvent event) {
        long duration = event.durationMs() == null ? 0 : event.durationMs();
        jdbc.sql("""
                        INSERT INTO step_metrics_minute (workflow_name, step_key, minute, attempts, failures,
                                                         dead_letters, duration_sum_ms, duration_max_ms)
                        VALUES (:workflow, :step, date_trunc('minute', CAST(:ts AS timestamptz)), 1, :failure, :dead,
                                :duration, :duration)
                        ON CONFLICT (workflow_name, step_key, minute) DO UPDATE SET
                            attempts = step_metrics_minute.attempts + 1,
                            failures = step_metrics_minute.failures + EXCLUDED.failures,
                            dead_letters = step_metrics_minute.dead_letters + EXCLUDED.dead_letters,
                            duration_sum_ms = step_metrics_minute.duration_sum_ms + EXCLUDED.duration_sum_ms,
                            duration_max_ms = GREATEST(step_metrics_minute.duration_max_ms, EXCLUDED.duration_max_ms)
                        """)
                .param("workflow", event.workflowName())
                .param("step", event.stepKey())
                .param("ts", event.timestamp().atOffset(ZoneOffset.UTC))
                .param("failure", event.eventType().failedAttempt() ? 1 : 0)
                .param("dead", event.eventType() == com.chronopulse.api.TelemetryEventType.TASK_DEAD_LETTER ? 1 : 0)
                .param("duration", duration)
                .update();
    }

    public void saveAlert(AnomalyAlert alert, String payloadJson) {
        jdbc.sql("""
                        INSERT INTO anomaly_alerts (alert_id, alert_type, workflow_name, step_key, attempts, failures,
                                                    failure_rate, payload)
                        VALUES (:id, :type, :workflow, :step, :attempts, :failures, :rate, CAST(:payload AS jsonb))
                        """)
                .param("id", alert.alertId())
                .param("type", alert.type().name())
                .param("workflow", alert.workflowName())
                .param("step", alert.stepKey())
                .param("attempts", alert.attempts())
                .param("failures", alert.failures())
                .param("rate", alert.failureRate())
                .param("payload", payloadJson)
                .update();
    }

    public List<MinuteBucket> minutes(String workflow, String step, int lastMinutes) {
        return jdbc.sql("""
                        SELECT minute, attempts, failures, dead_letters, duration_sum_ms, duration_max_ms
                        FROM step_metrics_minute
                        WHERE workflow_name = :workflow AND step_key = :step
                          AND minute >= date_trunc('minute', NOW()) - make_interval(mins => :minutes)
                        ORDER BY minute
                        """)
                .param("workflow", workflow)
                .param("step", step)
                .param("minutes", lastMinutes)
                .query((rs, n) -> new MinuteBucket(rs.getObject("minute", java.time.OffsetDateTime.class).toInstant(),
                        rs.getInt("attempts"), rs.getInt("failures"), rs.getInt("dead_letters"),
                        rs.getLong("duration_sum_ms"), rs.getLong("duration_max_ms")))
                .list();
    }

    /** Raw JSON of the most recent alerts, newest first. */
    public List<String> recentAlerts(int limit) {
        return jdbc.sql("SELECT payload::text FROM anomaly_alerts ORDER BY created_at DESC LIMIT :limit")
                .param("limit", limit)
                .query(String.class)
                .list();
    }

    public int deleteEventsBefore(Instant cutoff) {
        return deleteBefore("DELETE FROM execution_events WHERE occurred_at < :cutoff", cutoff);
    }

    public int deleteAlertsBefore(Instant cutoff) {
        return deleteBefore("DELETE FROM anomaly_alerts WHERE created_at < :cutoff", cutoff);
    }

    public int deleteMetricsBefore(Instant cutoff) {
        return deleteBefore("DELETE FROM step_metrics_minute WHERE minute < :cutoff", cutoff);
    }

    private int deleteBefore(String sql, Instant cutoff) {
        return jdbc.sql(sql).param("cutoff", cutoff.atOffset(ZoneOffset.UTC)).update();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
