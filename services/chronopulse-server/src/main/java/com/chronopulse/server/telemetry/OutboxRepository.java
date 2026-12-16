package com.chronopulse.server.telemetry;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for {@code outbox_events}. */
@Repository
public class OutboxRepository {

    /** Arbitrary but fixed: identifies "the outbox publisher" among Postgres advisory locks. */
    private static final long PUBLISHER_LOCK_KEY = 727_001L;

    public record OutboxRow(long id, String topic, String key, String payload) {
    }

    private final JdbcClient jdbc;

    public OutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void append(String topic, String key, String eventType, String payloadJson) {
        jdbc.sql("""
                        INSERT INTO outbox_events (topic, partition_key, event_type, payload)
                        VALUES (:topic, :key, :type, CAST(:payload AS jsonb))
                        """)
                .param("topic", topic)
                .param("key", key)
                .param("type", eventType)
                .param("payload", payloadJson)
                .update();
    }

    /**
     * Becomes the only publisher until the current transaction ends, or returns false if another
     * instance already is. Released automatically on commit or rollback.
     */
    public boolean tryBecomePublisher() {
        return Boolean.TRUE.equals(jdbc.sql("SELECT pg_try_advisory_xact_lock(:key)")
                .param("key", PUBLISHER_LOCK_KEY)
                .query(Boolean.class)
                .single());
    }

    /** The oldest unpublished events, in insertion order. */
    public List<OutboxRow> oldestUnpublished(int limit) {
        return jdbc.sql("""
                        SELECT id, topic, partition_key, payload::text AS payload
                        FROM outbox_events
                        WHERE published_at IS NULL
                        ORDER BY id
                        LIMIT :limit
                        """)
                .param("limit", limit)
                .query((rs, n) -> new OutboxRow(rs.getLong("id"), rs.getString("topic"),
                        rs.getString("partition_key"), rs.getString("payload")))
                .list();
    }

    public int markPublished(List<Long> ids) {
        return jdbc.sql("UPDATE outbox_events SET published_at = NOW() WHERE id = ANY(:ids)")
                .param("ids", ids.toArray(Long[]::new))
                .update();
    }

    public int deletePublishedBefore(Instant cutoff) {
        return jdbc.sql("DELETE FROM outbox_events WHERE published_at IS NOT NULL AND published_at < :cutoff")
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .update();
    }

    public long backlog() {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL").query(Long.class).single();
    }
}
