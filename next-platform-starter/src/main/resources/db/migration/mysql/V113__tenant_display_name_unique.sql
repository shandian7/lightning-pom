-- V113: the API promises a 409 for a duplicate display name. Use the same exact, case-sensitive
-- comparison on both engines rather than inheriting a server-specific default collation.

ALTER TABLE tenant
    MODIFY display_name VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL;

CREATE UNIQUE INDEX uq_tenant_display_name ON tenant (display_name);
