-- V164: MySQL twin of the SQLite audit outbox/read-model migration. The outbox row is written by
-- JdbcAuditRecorder inside the business transaction; audit-service drains it into its own read model.

CREATE TABLE audit_outbox (
    service VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    seq BIGINT NOT NULL,
    event_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    actor VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    action VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    target VARCHAR(256) NOT NULL COLLATE utf8mb4_bin,
    detail VARCHAR(2048) NOT NULL COLLATE utf8mb4_bin,
    occurred_at_epoch_millis BIGINT NOT NULL,
    prev_hash VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    hash VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (service, tenant_id, seq)
) ENGINE = InnoDB;

CREATE INDEX idx_audit_outbox_drain ON audit_outbox (occurred_at_epoch_millis, service, seq);

CREATE TABLE audit_read_event (
    service VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    seq BIGINT NOT NULL,
    event_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    actor VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    action VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    target VARCHAR(256) NOT NULL COLLATE utf8mb4_bin,
    detail VARCHAR(2048) NOT NULL COLLATE utf8mb4_bin,
    occurred_at_epoch_millis BIGINT NOT NULL,
    prev_hash VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    hash VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (service, tenant_id, seq)
) ENGINE = InnoDB;

CREATE INDEX idx_audit_read_event_tenant_time ON audit_read_event (tenant_id, occurred_at_epoch_millis);
CREATE INDEX idx_audit_read_event_tenant_seq ON audit_read_event (tenant_id, service, seq);

INSERT INTO audit_outbox
SELECT service, tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis, prev_hash, hash
FROM audit_event;
