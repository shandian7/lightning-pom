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
-- SQLite has no ALTER TABLE DROP CONSTRAINT, so the CHECK leaves the same way V16/V39 installed it: the table
-- is rebuilt under the name it has always had, with all ten columns, the composite key, the occurred-at index
-- and the rows carried over. A rebuild that forgot the index would leave every chain listing paying a scan,
-- which is the failure V11 records.
--
-- A foreign key is only enforced on a SQLite connection that has set PRAGMA foreign_keys=ON. That pragma is
-- per connection and cannot be turned on inside a transaction, so the schema cannot assume the deployment's
-- connection setup did it. The two triggers below are the part of the constraint that holds on every
-- connection: they refuse an INSERT and an UPDATE of action whose verb audit_action does not name. The
-- foreign key stays declared as the relational statement of the same rule - it is what a connection that does
-- enable the pragma checks, and what keeps this table's shape the same in both dialects - while the triggers
-- are what make the vocabulary a schema fact here. They are created before the rows are copied, so the rebuild
-- validates the chain it carries even on a connection that never enabled the pragma.

CREATE TABLE audit_action (
    code VARCHAR(64) NOT NULL,
    PRIMARY KEY (code)
);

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

ALTER TABLE audit_event RENAME TO audit_event_pre_v43;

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

INSERT INTO audit_event (tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis,
                         prev_hash, hash)
SELECT tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis, prev_hash, hash
FROM audit_event_pre_v43;

DROP TABLE audit_event_pre_v43;

CREATE INDEX idx_audit_event_occurred ON audit_event (occurred_at_epoch_millis);
