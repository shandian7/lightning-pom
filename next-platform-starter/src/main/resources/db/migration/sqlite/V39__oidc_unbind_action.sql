-- V39: unbinding an external identity joins the action vocabulary (T215).
--
-- Same shape as V24-V38 and for the same reason: SQLite cannot alter a CHECK in place, so the table is rebuilt
-- under its own name and the occurred-at index is re-created; a rebuild that forgot the index would leave every
-- chain listing paying a scan with nothing going red. MySQL only alters the constraint in its half of this pair.
--
-- The CHECK is one line on purpose: BoundedColumnInventoryTest reads constraints line by line.

ALTER TABLE audit_event RENAME TO audit_event_pre_v39;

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
    CONSTRAINT ck_audit_event_action CHECK (action IN ('agent.register', 'agent.revoke', 'asset.create', 'asset.update', 'asset.credential.rotate', 'asset.delete', 'asset.host_key.pin', 'asset.host_key.reset', 'command.dispatch', 'command.abort', 'docker.container.pause', 'docker.container.remove', 'docker.container.restart', 'docker.container.start', 'docker.container.stop', 'docker.container.unpause', 'docker.image.pull', 'docker.image.remove', 'docker.registry.create', 'docker.registry.delete', 'enrollment.code.create', 'file.chmod', 'file.compress', 'file.delete', 'file.download', 'file.extract', 'file.mkdir', 'file.push.start', 'file.push.finish', 'file.push.reconcile', 'file.pull.start', 'file.pull.finish', 'file.pull.reconcile', 'file.rename', 'file.transfer.cancel', 'file.upload', 'file.write', 'identity.bootstrap', 'identity.invitation.accept', 'identity.invitation.create', 'identity.invitation.revoke', 'identity.login', 'identity.membership.grant', 'identity.membership.revoke', 'identity.mfa.disable', 'identity.mfa.enroll', 'identity.mfa.reset', 'identity.oidc.bind', 'identity.oidc.unbind', 'identity.password.change', 'identity.password.reset', 'identity.session.evict', 'identity.tenant.create', 'identity.tenant.select', 'identity.user.create', 'identity.user.disable', 'identity.user.enable', 'terminal.open', 'terminal.close', 'script.create', 'script.update', 'script.delete', 'script.run'))
);

INSERT INTO audit_event (tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis,
                         prev_hash, hash)
SELECT tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis, prev_hash, hash
FROM audit_event_pre_v39;

DROP TABLE audit_event_pre_v39;

CREATE INDEX idx_audit_event_occurred ON audit_event (occurred_at_epoch_millis);
