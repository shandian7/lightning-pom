-- T245: see the MySQL twin. SQLite needs no engine clause.
CREATE TABLE tenant_member_rbac (
    tenant_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    marked_at_epoch_millis INTEGER NOT NULL,
    PRIMARY KEY (tenant_id, user_id)
);
