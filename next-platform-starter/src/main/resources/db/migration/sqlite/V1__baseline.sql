-- LightningPom baseline schema, SQLite (standalone delivery, single tenant).
--
-- Timestamps are stored as epoch milliseconds in both dialects on purpose. The domain type stays
-- java.time.Instant; only the column is numeric, so one JDBC code path serves SQLite and Postgres
-- without timezone-dependent conversions.

CREATE TABLE tenant (
    id VARCHAR(36) NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id)
);

CREATE TABLE enrollment_code (
    tenant_id VARCHAR(36) NOT NULL,
    digest VARCHAR(64) NOT NULL,
    agent_name VARCHAR(64) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    expires_at_epoch_millis BIGINT NOT NULL,
    redeemed_at_epoch_millis BIGINT,
    PRIMARY KEY (tenant_id, digest)
);

CREATE TABLE audit_event (
    tenant_id VARCHAR(36) NOT NULL,
    seq BIGINT NOT NULL,
    event_id VARCHAR(36) NOT NULL,
    actor VARCHAR(64) NOT NULL,
    action VARCHAR(64) NOT NULL,
    target VARCHAR(256) NOT NULL,
    detail VARCHAR(2048) NOT NULL,
    occurred_at_epoch_millis BIGINT NOT NULL,
    prev_hash VARCHAR(64) NOT NULL,
    hash VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, seq)
);

CREATE INDEX idx_audit_event_occurred ON audit_event (occurred_at_epoch_millis);
CREATE INDEX idx_enrollment_code_expiry ON enrollment_code (expires_at_epoch_millis);
