package com.chronopulse.server.telemetry;

import com.chronopulse.server.telemetry.OutboxRepository.OutboxRow;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Drains the outbox to Kafka, oldest first, in one transaction per batch: read, send every row and
 * wait for the broker's acknowledgements, mark them published, commit. If Kafka is unreachable the
 * sends fail, the transaction rolls back, and the same rows are tried again next pass. Nothing is
 * lost; at worst a crash between "sent" and "marked" sends a row twice, which is why every event
 * carries an id consumers deduplicate on.
 *
 * <p>Only one instance publishes at a time (a Postgres advisory lock). That keeps the global id
 * order, and with it the per-run order Kafka's per-key partitioning then preserves. Two publishers
 * draining in parallel could each send part of one run's events and interleave them.
 */
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxRepository outbox;
    private final KafkaOperations<String, String> kafka;
    private final TransactionTemplate tx;
    private final int batchSize;
    private final Duration sendTimeout;
    private final Duration retention;

    public OutboxPublisher(OutboxRepository outbox, KafkaOperations<String, String> kafka, TransactionTemplate tx,
                           int batchSize, Duration sendTimeout, Duration retention) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.tx = tx;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        this.retention = retention;
    }

    @Scheduled(fixedDelayString = "${chronopulse.telemetry.publish-interval-ms:500}")
    void scheduledPublish() {
        while (publishBatch() == batchSize) {
            // a full batch means there may be more; keep draining before pausing
        }
    }

    /** @return how many events were published (0 if another instance is publishing or Kafka is down) */
    public int publishBatch() {
        try {
            Integer published = tx.execute(status -> {
                if (!outbox.tryBecomePublisher()) {
                    return 0;
                }
                List<OutboxRow> rows = outbox.oldestUnpublished(batchSize);
                if (rows.isEmpty()) {
                    return 0;
                }
                CompletableFuture<?>[] sends = rows.stream()
                        .map(row -> kafka.send(row.topic(), row.key(), row.payload()))
                        .toArray(CompletableFuture[]::new);
                try {
                    CompletableFuture.allOf(sends).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while publishing", e);
                } catch (Exception e) {
                    throw new IllegalStateException("Kafka did not acknowledge the batch: " + e.getMessage(), e);
                }
                outbox.markPublished(rows.stream().map(OutboxRow::id).toList());
                return rows.size();
            });
            return published == null ? 0 : published;
        } catch (RuntimeException e) {
            log.warn("Outbox not published this pass, events stay queued: {}", e.getMessage());
            return 0;
        }
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
    void deleteOldPublishedEvents() {
        int deleted = outbox.deletePublishedBefore(Instant.now().minus(retention));
        if (deleted > 0) {
            log.info("Deleted {} published outbox events older than {}", deleted, retention);
        }
    }
}
