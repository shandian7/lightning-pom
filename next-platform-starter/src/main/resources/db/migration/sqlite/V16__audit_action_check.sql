-- V16: the same decision as the MySQL file, in the shape SQLite forces.
--
-- SQLite has no ALTER TABLE ADD CONSTRAINT, so the table is rebuilt under the name it has always had: the
-- table and column names the rest of the tree accounts for do not change, and the index that drops with the
-- old table is re-created below. A rebuild that forgot the index would leave every "this tenant's chain by
-- time" read paying a scan, with nothing in the application saying so - the same failure V11 records.
--
-- A database holding an action outside the list fails this migration. That is the point rather than a
-- regression: the vocabulary is now a schema fact, so an existing bad row becomes an operator finding instead
-- of a row the chain lists and nobody can interpret.
--
-- The CHECK is one line on purpose: BoundedColumnInventoryTest reads constraints line by line, and a clause
-- wrapped across lines would be a constraint the account silently stops seeing.

ALTER TABLE audit_event RENAME TO audit_event_pre_v16;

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
    PRIMARY KEY (tenant_id, seq),
    CONSTRAINT ck_audit_event_action CHECK (action IN ('agent.register', 'agent.revoke', 'asset.create', 'asset.update', 'asset.credential.rotate', 'asset.delete', 'asset.host_key.pin', 'asset.host_key.reset', 'command.dispatch', 'command.abort', 'enrollment.code.create', 'file.push.start', 'file.push.finish', 'file.push.reconcile', 'file.pull.start', 'file.pull.finish', 'file.pull.reconcile', 'file.transfer.cancel', 'identity.bootstrap', 'identity.login', 'identity.membership.grant', 'identity.membership.revoke', 'identity.password.change', 'identity.password.reset', 'identity.tenant.create', 'identity.tenant.select', 'identity.user.create', 'identity.user.disable', 'identity.user.enable', 'terminal.open', 'terminal.close'))
);

INSERT INTO audit_event (tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis,
                         prev_hash, hash)
SELECT tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis, prev_hash, hash
FROM audit_event_pre_v16;

DROP TABLE audit_event_pre_v16;

CREATE INDEX idx_audit_event_occurred ON audit_event (occurred_at_epoch_millis);
