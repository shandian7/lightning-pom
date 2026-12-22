-- V20: the same three script verbs as the SQLite file.
--
-- MySQL can drop and re-add a CHECK in place, so no rebuild here. The widened list is validated
-- against existing rows on ADD (8.0.16+), which is the point rather than a regression.

ALTER TABLE audit_event DROP CHECK ck_audit_event_action;

ALTER TABLE audit_event ADD CONSTRAINT ck_audit_event_action CHECK (action IN ('agent.register', 'agent.revoke', 'asset.create', 'asset.update', 'asset.credential.rotate', 'asset.delete', 'asset.host_key.pin', 'asset.host_key.reset', 'command.dispatch', 'command.abort', 'enrollment.code.create', 'file.push.start', 'file.push.finish', 'file.push.reconcile', 'file.pull.start', 'file.pull.finish', 'file.pull.reconcile', 'file.transfer.cancel', 'identity.bootstrap', 'identity.login', 'identity.membership.grant', 'identity.membership.revoke', 'identity.password.change', 'identity.password.reset', 'identity.tenant.create', 'identity.tenant.select', 'identity.user.create', 'identity.user.disable', 'identity.user.enable', 'terminal.open', 'terminal.close', 'script.create', 'script.update', 'script.delete'));
