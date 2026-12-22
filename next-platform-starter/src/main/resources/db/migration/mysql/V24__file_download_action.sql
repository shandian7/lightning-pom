-- V24: file.download joins the vocabulary with the first read half of M4 (T198).
--
-- Same shape as V21 and for the same reason: since T182 the action column is a schema fact, so a new verb
-- costs a migration in both dialects. MySQL can drop and re-add the CHECK in place; the added value is
-- validated against existing rows on ADD.
--
-- The CHECK is one line on purpose: BoundedColumnInventoryTest reads constraints line by line.

ALTER TABLE audit_event DROP CHECK ck_audit_event_action;

ALTER TABLE audit_event ADD CONSTRAINT ck_audit_event_action CHECK (action IN ('agent.register', 'agent.revoke', 'asset.create', 'asset.update', 'asset.credential.rotate', 'asset.delete', 'asset.host_key.pin', 'asset.host_key.reset', 'command.dispatch', 'command.abort', 'enrollment.code.create', 'file.download', 'file.push.start', 'file.push.finish', 'file.push.reconcile', 'file.pull.start', 'file.pull.finish', 'file.pull.reconcile', 'file.transfer.cancel', 'identity.bootstrap', 'identity.login', 'identity.membership.grant', 'identity.membership.revoke', 'identity.password.change', 'identity.password.reset', 'identity.tenant.create', 'identity.tenant.select', 'identity.user.create', 'identity.user.disable', 'identity.user.enable', 'terminal.open', 'terminal.close', 'script.create', 'script.update', 'script.delete', 'script.run'));
