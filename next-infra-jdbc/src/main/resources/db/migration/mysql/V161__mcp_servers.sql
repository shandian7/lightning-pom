-- V161: tenant-owned outbound MCP servers and their reviewed tool catalogue.
-- mcp_client remains the inbound Agent credential registry; these rows are external servers we call.

CREATE TABLE mcp_server (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    name VARCHAR(128) NOT NULL,
    description VARCHAR(500) NULL,
    transport VARCHAR(16) NOT NULL,
    url VARCHAR(1000) NOT NULL,
    headers_ciphertext TEXT NULL,
    headers_key_version INT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    request_timeout_millis INT NOT NULL DEFAULT 30000,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_mcp_server_name UNIQUE (tenant_id, name),
    CONSTRAINT ck_mcp_server_transport CHECK (transport IN ('STREAMABLE')),
    CONSTRAINT ck_mcp_server_timeout CHECK (request_timeout_millis BETWEEN 5000 AND 120000),
    CONSTRAINT ck_mcp_server_headers CHECK (
        (headers_ciphertext IS NULL AND headers_key_version IS NULL)
        OR (headers_ciphertext IS NOT NULL AND headers_key_version IS NOT NULL)
    )
) ENGINE = InnoDB;
CREATE INDEX idx_mcp_server_tenant_enabled ON mcp_server (tenant_id, enabled);

CREATE TABLE mcp_server_tool (
    tenant_id VARCHAR(36) NOT NULL,
    server_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    tool_name VARCHAR(128) NOT NULL,
    description TEXT NULL,
    input_schema LONGTEXT NOT NULL,
    definition_json LONGTEXT NOT NULL,
    definition_sha256 CHAR(64) NOT NULL,
    annotations_json TEXT NOT NULL,
    present BOOLEAN NOT NULL DEFAULT TRUE,
    review_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    risk_class VARCHAR(16) NULL,
    approved_definition_sha256 CHAR(64) NULL,
    approved_by VARCHAR(64) NULL,
    approved_at_epoch_millis BIGINT NULL,
    last_seen_at_epoch_millis BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, server_id, id),
    CONSTRAINT uq_mcp_server_tool_name UNIQUE (tenant_id, server_id, tool_name),
    CONSTRAINT fk_mcp_server_tool_server FOREIGN KEY (tenant_id, server_id)
        REFERENCES mcp_server (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_mcp_server_tool_review CHECK (review_status IN ('PENDING', 'APPROVED', 'BLOCKED')),
    CONSTRAINT ck_mcp_server_tool_risk CHECK (risk_class IS NULL OR risk_class IN ('READ_ONLY', 'WRITE'))
) ENGINE = InnoDB;
CREATE INDEX idx_mcp_server_tool_review
    ON mcp_server_tool (tenant_id, server_id, review_status, present);

INSERT INTO audit_action (code) VALUES ('mcp.server.create');
INSERT INTO audit_action (code) VALUES ('mcp.server.update');
INSERT INTO audit_action (code) VALUES ('mcp.server.delete');
INSERT INTO audit_action (code) VALUES ('mcp.server.test');
INSERT INTO audit_action (code) VALUES ('mcp.server_tool.review');
INSERT INTO audit_action (code) VALUES ('mcp.tool.invoke');

INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_MCP_SERVERS');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'USE_EXTERNAL_MCP');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'USE_EXTERNAL_MCP');

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tr.tenant_id, tr.id, 'MANAGE_MCP_SERVERS' FROM tenant_role tr WHERE tr.slug = 'owner';
INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tr.tenant_id, tr.id, 'USE_EXTERNAL_MCP' FROM tenant_role tr WHERE tr.slug IN ('owner', 'operator');

UPDATE tenant_member_rbac SET version = version + 1;
