-- V14: PostgreSQL twin of the audit outbox/read-model migration. The same (service, tenant, seq)
-- identity keys both tables, so a replayed relay batch is an idempotent no-op.

CREATE TABLE audit_outbox (
    service varchar(64) NOT NULL,
    tenant_id varchar(36) NOT NULL,
    seq bigint NOT NULL,
    event_id varchar(36) NOT NULL,
    actor varchar(64) NOT NULL,
    action varchar(64) NOT NULL,
    target varchar(256) NOT NULL,
    detail varchar(2048) NOT NULL,
    occurred_at_epoch_millis bigint NOT NULL,
    prev_hash varchar(64) NOT NULL,
    hash varchar(64) NOT NULL,
    PRIMARY KEY (service, tenant_id, seq)
);

CREATE INDEX idx_audit_outbox_drain ON audit_outbox (occurred_at_epoch_millis, service, seq);

CREATE TABLE audit_read_event (
    service varchar(64) NOT NULL,
    tenant_id varchar(36) NOT NULL,
    seq bigint NOT NULL,
    event_id varchar(36) NOT NULL,
    actor varchar(64) NOT NULL,
    action varchar(64) NOT NULL,
    target varchar(256) NOT NULL,
    detail varchar(2048) NOT NULL,
    occurred_at_epoch_millis bigint NOT NULL,
    prev_hash varchar(64) NOT NULL,
    hash varchar(64) NOT NULL,
    PRIMARY KEY (service, tenant_id, seq)
);

CREATE INDEX idx_audit_read_event_tenant_time ON audit_read_event (tenant_id, occurred_at_epoch_millis);
CREATE INDEX idx_audit_read_event_tenant_seq ON audit_read_event (tenant_id, service, seq);

INSERT INTO audit_outbox
SELECT service, tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis, prev_hash, hash
FROM audit_event;
