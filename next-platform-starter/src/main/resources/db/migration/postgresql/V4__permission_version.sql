-- Per (tenant,user) permission-snapshot version, carried on the marker row that already exists exactly when
-- dynamic RBAC governs the pair. See the SQLite twin for why zero is a real version.
ALTER TABLE tenant_member_rbac ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
