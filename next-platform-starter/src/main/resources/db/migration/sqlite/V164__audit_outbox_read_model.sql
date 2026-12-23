-- V164: the audit read side gets its own materialized view of the writers' chains.
--
-- Each service still appends to its own local chain inside the business transaction. The same INSERT
-- writes one row to audit_outbox in that transaction, so an event cannot be committed without its
-- relay request. audit-service alone drains the outbox into audit_read_event and answers queries from
-- that table; it no longer reads the writers' chain table directly. Replaying a row is harmless: the
-- read model is keyed by (service, tenant, seq), the same identity the chain uses.

CREATE TABLE audit_outbox (
    service VARCHAR(64) NOT NULL,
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
    PRIMARY KEY (service, tenant_id, seq)
);

CREATE INDEX idx_audit_outbox_drain ON audit_outbox (occurred_at_epoch_millis, service, seq);

CREATE TABLE audit_read_event (
    service VARCHAR(64) NOT NULL,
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
    PRIMARY KEY (service, tenant_id, seq)
);

CREATE INDEX idx_audit_read_event_tenant_time ON audit_read_event (tenant_id, occurred_at_epoch_millis);
CREATE INDEX idx_audit_read_event_tenant_seq ON audit_read_event (tenant_id, service, seq);

-- Historical rows predate the outbox. Copy them once so a fresh deployment's read side opens with
-- the chain it already has instead of silently starting from tomorrow's events.
INSERT INTO audit_outbox
SELECT service, tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis, prev_hash, hash
FROM audit_event;
