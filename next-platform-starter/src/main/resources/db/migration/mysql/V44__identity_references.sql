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
-- stable, and the key cannot refuse a write the application performs. Each child column is also the
-- leftmost column of an index MySQL can use for the foreign key - app_membership's primary key on
-- (user_id, tenant_id, role), uq_app_user_oidc_user on (user_id, issuer), ix_operator_session_user_tenant
-- on (user_id, tenant_id) and app_user_mfa's primary key on (user_id) - so these keys create no index the
-- migrations do not already name, and ConstraintIndexInventoryTest keeps reading the same object set.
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
-- The SQLite half cannot add a constraint in place: it rebuilds the same four tables and installs the
-- BEFORE INSERT/UPDATE triggers that hold on a connection which never enabled PRAGMA foreign_keys. Both
-- halves declare the same four keys, and the SQLite rebuild re-creates the indexes it drops with the old
-- tables.

ALTER TABLE app_membership
    ADD CONSTRAINT fk_app_membership_user FOREIGN KEY (user_id) REFERENCES app_user (id);

ALTER TABLE operator_session
    ADD CONSTRAINT fk_operator_session_user FOREIGN KEY (user_id) REFERENCES app_user (id);

ALTER TABLE app_user_oidc
    ADD CONSTRAINT fk_app_user_oidc_user FOREIGN KEY (user_id) REFERENCES app_user (id);

ALTER TABLE app_user_mfa
    ADD CONSTRAINT fk_app_user_mfa_user FOREIGN KEY (user_id) REFERENCES app_user (id);
