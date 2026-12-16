-- V3: transactional outbox for telemetry (phase 7, spec gap G2).
--
-- Every state change inserts its event here in the same transaction as the change itself, so an
-- event exists if and only if the change committed. A publisher drains the table to Kafka.

CREATE TABLE outbox_events (
    id            BIGSERIAL PRIMARY KEY,
    topic         VARCHAR(128) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    event_type    VARCHAR(64)  NOT NULL,
    payload       JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at  TIMESTAMPTZ
);

-- Only the backlog is indexed: published rows never enter this index.
CREATE INDEX idx_outbox_unpublished ON outbox_events (id) WHERE published_at IS NULL;
