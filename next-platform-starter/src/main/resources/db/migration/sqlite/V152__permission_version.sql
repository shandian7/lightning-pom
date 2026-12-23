-- Per (tenant,user) permission-snapshot version, carried on the marker row that already exists exactly when
-- dynamic RBAC governs the pair. The request path reads it before using a cached snapshot: any write that
-- changes what a person may do bumps it in the same transaction, and another node's cache - which compares
-- against this same column - simply misses. Zero means "never bumped since the migration"; it is a real
-- version, not an absence.
ALTER TABLE tenant_member_rbac ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
