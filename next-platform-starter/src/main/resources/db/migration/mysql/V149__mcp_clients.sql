-- V149: registered MCP clients, revocable one row at a time.
--
-- The plaintext token is shown once at registration. The row keeps a SHA-256 for the request-time comparison and
-- an AES-GCM sealed copy for the management page's connectivity check; neither is ever returned by a read route.
-- Revocation is a timestamp so the audit chain keeps naming the client that made a call.
CREATE TABLE mcp_client (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    client_id VARCHAR(32) NOT NULL,
    name VARCHAR(128) NOT NULL,
    role VARCHAR(16) NOT NULL,
    token_prefix VARCHAR(16) NOT NULL,
    token_sha256 VARCHAR(64) NOT NULL,
    token_ciphertext VARCHAR(1024) NOT NULL,
    token_key_version INT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    revoked_at_epoch_millis BIGINT NULL,
    last_used_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_mcp_client_id UNIQUE (tenant_id, client_id),
    CONSTRAINT uq_mcp_client_name UNIQUE (tenant_id, name),
    CONSTRAINT ck_mcp_client_role CHECK (role IN ('OBSERVER', 'OPERATOR', 'OWNER'))
);
CREATE INDEX idx_mcp_client_tenant ON mcp_client (tenant_id, created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('mcp.client.create');
INSERT INTO audit_action (code) VALUES ('mcp.client.revoke');
