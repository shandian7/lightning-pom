-- V7: the credential-rotation guard and the single-use MCP confirmation, as increments.
--
-- MySQL and SQLite ship these in their V155 and V156. The PostgreSQL baseline stays byte-for-byte as
-- released - editing V1 changes its checksum and Flyway refuses to start on every installed deployment -
-- so both tables arrive here instead.
--
-- credential_rotation_guard is one row that serialises concurrent rotations on the version check, which is
-- what closes the TOCTOU window between reading the newest referenced key version and sealing to the next
-- one. mcp_confirmation is keyed by the token's own random jti so a conditional DELETE spends a
-- confirmation once; expired rows are swept on each remember.

CREATE TABLE credential_rotation_guard (
  id bigint NOT NULL,
  version bigint NOT NULL,
  PRIMARY KEY (id)
);

INSERT INTO credential_rotation_guard (id, version) VALUES (1, 0) ON CONFLICT (id) DO NOTHING;

CREATE TABLE mcp_confirmation (
  jti varchar(36) NOT NULL,
  expires_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (jti)
);
