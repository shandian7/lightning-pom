-- V44: the identity rows that name an account are held to it by the engine.
--
-- Four tables carry a user_id that every write path in the tree means as an app_user.id: app_membership
-- (a person's roles in one tenant), operator_session (one row per signed-in browser), app_user_oidc (an
-- external identity bound to a local account) and app_user_mfa (that account's TOTP registration). Until
-- now only the application kept them agreeing with app_user; db/checks/tenant-invariants.sql counts an
-- orphan membership or session as a bug precisely because the joins that read them silently lose the row.
-- The engine can hold the same rule.
--
-- No code path deletes an app_user row: SetAccountStatusUseCase suspends (status = 'DISABLED'), and a
-- membership revoke deletes the role row, not the account. The parent side of every key is therefore
-- stable, and the key cannot refuse a write the application performs.
--
-- Adding a key validates the rows already in the database, so a deployment that carries an orphan fails
-- here instead of keeping it - the same operator finding V16 and V43 chose. The repair is the one
-- db/checks/tenant-invariants.sql already states as an expected zero: the orphan_* questions read exactly
-- the rows these keys refuse to carry across.
--
-- Three relations are deliberately absent, and the reasons are written down so the next reader does not
-- add them as "the same fix":
--   * file_transfer (tenant_id, agent_id) -> agent (tenant_id, id): the transfer ledger's port is
--     implementation-neutral and TransferLedgerTck opens rows for a machine the roster does not hold
--     (the in-memory adapter has no fleet, and the ledger is operational state written from the wire).
--     The key would make the JDBC adapter refuse a write its port accepts - a contract change rather
--     than an integrity fix.
--   * every *.tenant_id -> tenant (id): the standalone delivery's bootstrap tenant is a real scope with
--     no tenant row (BootstrapAdminAccount writes the first roster and audit event, not the tenant table),
--     so that key would refuse a healthy fresh install. db/checks/tenant-invariants.sql already records
--     the same finding in its closing comment.
--   * attribution columns (account_invitation.created_by, asset.created_by, script.created_by and the
--     like): they say who acted, not who owns the row. The hashed chain is the attribution record, and an
--     invitation has to outlive a suspended operator; a key here would turn a display column into a
--     lifecycle rule nobody designed.
--
-- SQLite has no ALTER TABLE ADD CONSTRAINT, so each table is rebuilt under the name it has always had,
-- the shape V11 and V43 used: rename the old table out of the way, create the new one with the key,
-- install the triggers, copy the rows, drop the old table, re-create the indexes. A foreign key is only
-- enforced on a connection that set PRAGMA foreign_keys=ON, and that pragma is per connection, so the
-- BEFORE INSERT/UPDATE triggers are the part of the rule every connection gets; the declared key is the
-- relational statement of the same rule and what a connection that enables the pragma checks. The
-- triggers are created before the rows are copied, so a database that already holds a row naming no
-- account fails this migration rather than carrying it - which is also the only reason the copy below can
-- run before the old table is dropped.
--
-- The MySQL half states the same four keys with ADD CONSTRAINT. Every named index dropped with an old
-- table here is re-created below: a rebuild that forgot one would leave a roster or session listing paying
-- a scan, and no assertion in the application would ever say so (V11 records that failure).

ALTER TABLE app_membership RENAME TO app_membership_pre_v44;

CREATE TABLE app_membership (
    user_id VARCHAR(36) NOT NULL,
    tenant_id VARCHAR(36) NOT NULL,
    role VARCHAR(16) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (user_id, tenant_id, role),
    CONSTRAINT ck_membership_role CHECK (role IN ('OWNER', 'OPERATOR', 'OBSERVER')),
    CONSTRAINT fk_app_membership_user FOREIGN KEY (user_id) REFERENCES app_user (id)
);

CREATE TRIGGER trg_app_membership_user_insert BEFORE INSERT ON app_membership
WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE id = NEW.user_id)
BEGIN
    SELECT RAISE(ABORT, 'app_membership.user_id names no app_user row');
END;

CREATE TRIGGER trg_app_membership_user_update BEFORE UPDATE OF user_id ON app_membership
WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE id = NEW.user_id)
BEGIN
    SELECT RAISE(ABORT, 'app_membership.user_id names no app_user row');
END;

INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)
SELECT user_id, tenant_id, role, created_at_epoch_millis FROM app_membership_pre_v44;

DROP TABLE app_membership_pre_v44;

CREATE INDEX idx_membership_tenant ON app_membership (tenant_id, role);

ALTER TABLE operator_session RENAME TO operator_session_pre_v44;

CREATE TABLE operator_session (
    id VARCHAR(36) NOT NULL,
    session_digest VARCHAR(64) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    tenant_id VARCHAR(36) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    last_seen_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_operator_session_user FOREIGN KEY (user_id) REFERENCES app_user (id)
);

CREATE TRIGGER trg_operator_session_user_insert BEFORE INSERT ON operator_session
WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE id = NEW.user_id)
BEGIN
    SELECT RAISE(ABORT, 'operator_session.user_id names no app_user row');
END;

CREATE TRIGGER trg_operator_session_user_update BEFORE UPDATE OF user_id ON operator_session
WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE id = NEW.user_id)
BEGIN
    SELECT RAISE(ABORT, 'operator_session.user_id names no app_user row');
END;

INSERT INTO operator_session (id, session_digest, user_id, tenant_id, created_at_epoch_millis,
                              last_seen_at_epoch_millis)
SELECT id, session_digest, user_id, tenant_id, created_at_epoch_millis, last_seen_at_epoch_millis
FROM operator_session_pre_v44;

DROP TABLE operator_session_pre_v44;

CREATE UNIQUE INDEX uq_operator_session_digest ON operator_session (session_digest);
CREATE INDEX ix_operator_session_user_tenant ON operator_session (user_id, tenant_id);
CREATE INDEX ix_operator_session_tenant_seen ON operator_session (tenant_id, last_seen_at_epoch_millis);
CREATE INDEX ix_operator_session_last_seen ON operator_session (last_seen_at_epoch_millis);

ALTER TABLE app_user_oidc RENAME TO app_user_oidc_pre_v44;

CREATE TABLE app_user_oidc (
    user_id VARCHAR(36) NOT NULL,
    issuer VARCHAR(255) NOT NULL,
    subject VARCHAR(255) NOT NULL,
    email VARCHAR(320) NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    last_login_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (issuer, subject),
    CONSTRAINT fk_app_user_oidc_user FOREIGN KEY (user_id) REFERENCES app_user (id)
);

CREATE TRIGGER trg_app_user_oidc_user_insert BEFORE INSERT ON app_user_oidc
WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE id = NEW.user_id)
BEGIN
    SELECT RAISE(ABORT, 'app_user_oidc.user_id names no app_user row');
END;

CREATE TRIGGER trg_app_user_oidc_user_update BEFORE UPDATE OF user_id ON app_user_oidc
WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE id = NEW.user_id)
BEGIN
    SELECT RAISE(ABORT, 'app_user_oidc.user_id names no app_user row');
END;

INSERT INTO app_user_oidc (user_id, issuer, subject, email, created_at_epoch_millis,
                           last_login_at_epoch_millis)
SELECT user_id, issuer, subject, email, created_at_epoch_millis, last_login_at_epoch_millis
FROM app_user_oidc_pre_v44;

DROP TABLE app_user_oidc_pre_v44;

CREATE UNIQUE INDEX uq_app_user_oidc_user ON app_user_oidc (user_id, issuer);

ALTER TABLE app_user_mfa RENAME TO app_user_mfa_pre_v44;

CREATE TABLE app_user_mfa (
    user_id VARCHAR(36) NOT NULL,
    secret_ciphertext VARCHAR(512) NOT NULL,
    confirmed_at_epoch_millis BIGINT NULL,
    last_used_step BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (user_id),
    CONSTRAINT fk_app_user_mfa_user FOREIGN KEY (user_id) REFERENCES app_user (id)
);

CREATE TRIGGER trg_app_user_mfa_user_insert BEFORE INSERT ON app_user_mfa
WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE id = NEW.user_id)
BEGIN
    SELECT RAISE(ABORT, 'app_user_mfa.user_id names no app_user row');
END;

CREATE TRIGGER trg_app_user_mfa_user_update BEFORE UPDATE OF user_id ON app_user_mfa
WHEN NOT EXISTS (SELECT 1 FROM app_user WHERE id = NEW.user_id)
BEGIN
    SELECT RAISE(ABORT, 'app_user_mfa.user_id names no app_user row');
END;

INSERT INTO app_user_mfa (user_id, secret_ciphertext, confirmed_at_epoch_millis, last_used_step,
                          created_at_epoch_millis, updated_at_epoch_millis)
SELECT user_id, secret_ciphertext, confirmed_at_epoch_millis, last_used_step, created_at_epoch_millis,
       updated_at_epoch_millis
FROM app_user_mfa_pre_v44;

DROP TABLE app_user_mfa_pre_v44;
