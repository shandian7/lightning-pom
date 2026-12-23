-- V29: the operator session registry (roadmap M5, design in docs/T205-sessions.md).
--
-- One row per signed-in browser session. The key is a digest of a random token kept in the HttpSession, never
-- the container's session id: the id changes on login and on every tenant switch, while the token does not.
-- The raw token is not stored, so a table an operator can read holds no credential that opens a session.
--
-- tenant_id is the tenant the session is standing in. A role change ends the rows for that person in that
-- tenant; a suspension ends every row the person holds. last_seen is written at most once per minute per
-- session and is what the online list filters on.

CREATE TABLE operator_session (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    session_digest VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    user_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    last_seen_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_operator_session_digest ON operator_session (session_digest);
CREATE INDEX ix_operator_session_user_tenant ON operator_session (user_id, tenant_id);
CREATE INDEX ix_operator_session_tenant_seen ON operator_session (tenant_id, last_seen_at_epoch_millis);
CREATE INDEX ix_operator_session_last_seen ON operator_session (last_seen_at_epoch_millis);
