-- V113: the API promises a 409 for a duplicate display name. SQLite's default BINARY collation keeps
-- the contract case-sensitive and matches the explicit MySQL collation below.

CREATE UNIQUE INDEX uq_tenant_display_name ON tenant (display_name);
