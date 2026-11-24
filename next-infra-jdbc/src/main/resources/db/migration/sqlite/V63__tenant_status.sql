-- Platform tenant lifecycle lives in a side table so the original tenant row is never altered.
CREATE TABLE tenant_status (
    tenant_id VARCHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    changed_at_epoch_millis INTEGER NOT NULL,
    PRIMARY KEY (tenant_id)
);
