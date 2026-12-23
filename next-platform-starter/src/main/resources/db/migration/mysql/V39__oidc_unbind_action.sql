-- V39: unbinding an external identity joins the action vocabulary (T215).
--
-- Same shape as V24-V38: the action column is a schema fact, so a new verb costs a migration in both dialects.
-- SQLite rebuilds the table and re-creates the occurred-at index; MySQL only alters the constraint.
--
-- The CHECK is one line on purpose: BoundedColumnInventoryTest reads constraints line by line.

ALTER TABLE audit_event DROP CHECK ck_audit_event_action;

ALTER TABLE audit_event ADD CONSTRAINT ck_audit_event_action CHECK (action IN ('agent.register', 'agent.revoke', 'asset.create', 'asset.update', 'asset.credential.rotate', 'asset.delete', 'asset.host_key.pin', 'asset.host_key.reset', 'command.dispatch', 'command.abort', 'docker.container.pause', 'docker.container.remove', 'docker.container.restart', 'docker.container.start', 'docker.container.stop', 'docker.container.unpause', 'docker.image.pull', 'docker.image.remove', 'docker.registry.create', 'docker.registry.delete', 'enrollment.code.create', 'file.chmod', 'file.compress', 'file.delete', 'file.download', 'file.extract', 'file.mkdir', 'file.push.start', 'file.push.finish', 'file.push.reconcile', 'file.pull.start', 'file.pull.finish', 'file.pull.reconcile', 'file.rename', 'file.transfer.cancel', 'file.upload', 'file.write', 'identity.bootstrap', 'identity.invitation.accept', 'identity.invitation.create', 'identity.invitation.revoke', 'identity.login', 'identity.membership.grant', 'identity.membership.revoke', 'identity.mfa.disable', 'identity.mfa.enroll', 'identity.mfa.reset', 'identity.oidc.bind', 'identity.oidc.unbind', 'identity.password.change', 'identity.password.reset', 'identity.session.evict', 'identity.tenant.create', 'identity.tenant.select', 'identity.user.create', 'identity.user.disable', 'identity.user.enable', 'terminal.open', 'terminal.close', 'script.create', 'script.update', 'script.delete', 'script.run'));
