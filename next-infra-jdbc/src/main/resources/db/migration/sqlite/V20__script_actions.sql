-- V20: the script library's three verbs join the action vocabulary (roadmap M3).
--
-- Same shape as V16 and for the same reason: since T182 the action column is a schema fact, so a new
-- verb costs a migration in both dialects. SQLite cannot alter a CHECK in place, so the table is rebuilt
-- under its own name and the occurred-at index is re-created; a rebuild that forgot the index would
-- leave every chain listing paying a scan with nothing going red.
--
-- script.run is deliberately NOT here yet: it lands with the execution slice, and adding a verb the
-- chain never writes would be a vocabulary entry with no witness.
--
-- The CHECK is one line on purpose: BoundedColumnInventoryTest reads constraints line by line, and a
-- clause wrapped across lines would be a constraint the account silently stops seeing.

ALTER TABLE audit_event RENAME TO audit_event_pre_v20;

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
    CONSTRAINT ck_audit_event_action CHECK (action IN ('agent.register', 'agent.revoke', 'asset.create', 'asset.update', 'asset.credential.rotate', 'asset.delete', 'asset.host_key.pin', 'asset.host_key.reset', 'command.dispatch', 'command.abort', 'enrollment.code.create', 'file.push.start', 'file.push.finish', 'file.push.reconcile', 'file.pull.start', 'file.pull.finish', 'file.pull.reconcile', 'file.transfer.cancel', 'identity.bootstrap', 'identity.login', 'identity.membership.grant', 'identity.membership.revoke', 'identity.password.change', 'identity.password.reset', 'identity.tenant.create', 'identity.tenant.select', 'identity.user.create', 'identity.user.disable', 'identity.user.enable', 'terminal.open', 'terminal.close', 'script.create', 'script.update', 'script.delete'))
);

INSERT INTO audit_event (tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis,
                         prev_hash, hash)
SELECT tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis, prev_hash, hash
FROM audit_event_pre_v20;

DROP TABLE audit_event_pre_v20;

CREATE INDEX idx_audit_event_occurred ON audit_event (occurred_at_epoch_millis);
