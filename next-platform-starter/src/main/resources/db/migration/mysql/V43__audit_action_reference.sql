-- V43: the audit action vocabulary moves from a CHECK list to the audit_action reference table.
--
-- Since V16 a new chain verb meant moving the CHECK on audit_event.action in both dialects: MySQL dropped and
-- re-added the constraint over the whole list, SQLite rebuilt audit_event and re-created the occurred-at index.
-- The list has to stay a schema fact - it is the one field an operator filters the chain by - but the price of
-- one changed word was a rewrite of the append-only table. audit_action holds one row per verb, and
-- audit_event.action is a foreign key into it: a new verb is one INSERT per dialect in a new migration, and the
-- engine still refuses a verb Java never declares.
--
-- The VALUES below are that list, still a second copy of the vocabulary the chain-writing classes declare.
-- AuditActionVocabularyInventoryTest reads the INSERT rows out of the migration directory - a later migration
-- that adds a verb appends its own - and compares the set, in both directions, with those constants; a new
-- action and its seed row therefore have to move together.
--
-- Adding the key validates the rows already in audit_event, so a deployment that already holds a verb nobody
-- can look up fails here instead of carrying it - the same operator finding V16 chose. audit_action.code is
-- utf8mb4_bin because audit_event.action is: MySQL refuses a foreign key between columns whose collations
-- differ, and making the verb the primary key is what keeps the reference table from being a second list with
-- no address.
--
-- The CHECK this file removes is ck_audit_event_action (V16, widened by V20-V39). DROP CHECK is the 8.0.16+
-- spelling and the one V20 already runs; this project's servers are 8.4. The key goes on before the old gate
-- comes off, so a failed validation leaves the schema refusing unknown verbs exactly as it did before.

CREATE TABLE audit_action (
    code VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (code)
) ENGINE = InnoDB;

INSERT INTO audit_action (code) VALUES
    ('agent.register'),
    ('agent.revoke'),
    ('asset.create'),
    ('asset.credential.rotate'),
    ('asset.delete'),
    ('asset.host_key.pin'),
    ('asset.host_key.reset'),
    ('asset.update'),
    ('command.abort'),
    ('command.dispatch'),
    ('docker.container.pause'),
    ('docker.container.remove'),
    ('docker.container.restart'),
    ('docker.container.start'),
    ('docker.container.stop'),
    ('docker.container.unpause'),
    ('docker.image.pull'),
    ('docker.image.remove'),
    ('docker.registry.create'),
    ('docker.registry.delete'),
    ('enrollment.code.create'),
    ('file.chmod'),
    ('file.compress'),
    ('file.delete'),
    ('file.download'),
    ('file.extract'),
    ('file.mkdir'),
    ('file.pull.finish'),
    ('file.pull.reconcile'),
    ('file.pull.start'),
    ('file.push.finish'),
    ('file.push.reconcile'),
    ('file.push.start'),
    ('file.rename'),
    ('file.transfer.cancel'),
    ('file.upload'),
    ('file.write'),
    ('identity.bootstrap'),
    ('identity.invitation.accept'),
    ('identity.invitation.create'),
    ('identity.invitation.revoke'),
    ('identity.login'),
    ('identity.membership.grant'),
    ('identity.membership.revoke'),
    ('identity.mfa.disable'),
    ('identity.mfa.enroll'),
    ('identity.mfa.reset'),
    ('identity.oidc.bind'),
    ('identity.oidc.unbind'),
    ('identity.password.change'),
    ('identity.password.reset'),
    ('identity.session.evict'),
    ('identity.tenant.create'),
    ('identity.tenant.select'),
    ('identity.user.create'),
    ('identity.user.disable'),
    ('identity.user.enable'),
    ('script.create'),
    ('script.delete'),
    ('script.run'),
    ('script.update'),
    ('terminal.close'),
    ('terminal.open');

ALTER TABLE audit_event
    ADD CONSTRAINT fk_audit_event_action FOREIGN KEY (action) REFERENCES audit_action (code);

ALTER TABLE audit_event DROP CHECK ck_audit_event_action;
