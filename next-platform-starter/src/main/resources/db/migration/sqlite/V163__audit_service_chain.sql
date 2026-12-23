-- V163: the audit chain is per service, not one global order per tenant.
--
-- See the PostgreSQL V13 twin for the reasoning. Existing rows were written by the pre-split control
-- plane and are copied across with the reserved marker 'control-plane'; their sequence numbers and
-- hash links are left untouched so a pre-split chain still verifies. The marker is the compatibility
-- switch in AuditChain, and no live service uses it.
--
-- SQLite has no ALTER TABLE ADD CONSTRAINT or primary-key change, so both tables are rebuilt under
-- the names they have always had. The audit_event rebuild keeps the action vocabulary foreign key,
-- both guards and the age index that V43 left behind; a rebuild that dropped them would make the
-- vocabulary unenforced and the tail scan silent.

-- The two guards were attached to audit_event by V43. With legacy_alter_table on, renaming the
-- table leaves those trigger names in the schema, so they must be dropped before the rebuilt table
-- recreates them; otherwise the rebuild stops at "trigger already exists".
DROP TRIGGER IF EXISTS trg_audit_event_action_insert;
DROP TRIGGER IF EXISTS trg_audit_event_action_update;

ALTER TABLE audit_event RENAME TO audit_event_pre_v163;

CREATE TABLE audit_event (
    service VARCHAR(64) NOT NULL DEFAULT 'control-plane',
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
    PRIMARY KEY (service, tenant_id, seq),
    CONSTRAINT fk_audit_event_action FOREIGN KEY (action) REFERENCES audit_action (code)
);

CREATE TRIGGER trg_audit_event_action_insert BEFORE INSERT ON audit_event
WHEN NOT EXISTS (SELECT 1 FROM audit_action WHERE code = NEW.action)
BEGIN
    SELECT RAISE(ABORT, 'audit_event.action is not in the audit_action vocabulary');
END;

CREATE TRIGGER trg_audit_event_action_update BEFORE UPDATE OF action ON audit_event
WHEN NOT EXISTS (SELECT 1 FROM audit_action WHERE code = NEW.action)
BEGIN
    SELECT RAISE(ABORT, 'audit_event.action is not in the audit_action vocabulary');
END;

INSERT INTO audit_event (service, tenant_id, seq, event_id, actor, action, target, detail,
                         occurred_at_epoch_millis, prev_hash, hash)
SELECT 'control-plane', tenant_id, seq, event_id, actor, action, target, detail,
       occurred_at_epoch_millis, prev_hash, hash
FROM audit_event_pre_v163;

DROP TABLE audit_event_pre_v163;

CREATE INDEX idx_audit_event_occurred ON audit_event (occurred_at_epoch_millis);

ALTER TABLE chain_head RENAME TO chain_head_pre_v163;

CREATE TABLE chain_head (
    service VARCHAR(64) NOT NULL DEFAULT 'control-plane',
    tenant_id VARCHAR(36) NOT NULL,
    seq BIGINT NOT NULL,
    last_hash VARCHAR(64) NOT NULL,
    PRIMARY KEY (service, tenant_id)
);

INSERT INTO chain_head (service, tenant_id, seq, last_hash)
SELECT 'control-plane', tenant_id, seq, last_hash
FROM chain_head_pre_v163;

DROP TABLE chain_head_pre_v163;
