-- V28: ending another operator's session joins the action vocabulary (T205).
--
-- Same shape as V24-V27: the action column is a schema fact, so a new verb costs a migration in both dialects.
-- Kept separate from V29 because SchemaParityTest compares the CREATE TABLE set of each migration file pair:
-- this file only alters the constraint on MySQL while SQLite rebuilds the table, which is the accepted
-- one-sided shape, and V29 then declares operator_session identically in both dialects.
--
-- The CHECK is one line on purpose: BoundedColumnInventoryTest reads constraints line by line.

ALTER TABLE audit_event DROP CHECK ck_audit_event_action;

ALTER TABLE audit_event ADD CONSTRAINT ck_audit_event_action CHECK (action IN ('agent.register', 'agent.revoke', 'asset.create', 'asset.update', 'asset.credential.rotate', 'asset.delete', 'asset.host_key.pin', 'asset.host_key.reset', 'command.dispatch', 'command.abort', 'enrollment.code.create', 'file.chmod', 'file.compress', 'file.delete', 'file.download', 'file.extract', 'file.mkdir', 'file.push.start', 'file.push.finish', 'file.push.reconcile', 'file.pull.start', 'file.pull.finish', 'file.pull.reconcile', 'file.rename', 'file.transfer.cancel', 'file.upload', 'file.write', 'identity.bootstrap', 'identity.login', 'identity.membership.grant', 'identity.membership.revoke', 'identity.password.change', 'identity.password.reset', 'identity.session.evict', 'identity.tenant.create', 'identity.tenant.select', 'identity.user.create', 'identity.user.disable', 'identity.user.enable', 'terminal.open', 'terminal.close', 'script.create', 'script.update', 'script.delete', 'script.run'));
