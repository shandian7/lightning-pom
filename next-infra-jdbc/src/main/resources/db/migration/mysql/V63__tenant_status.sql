-- Platform tenant lifecycle lives in a side table so the original tenant row (and the V60 replay scenario)
-- is never altered. A tenant with no row is ACTIVE, which is also the standalone bootstrap's state.
CREATE TABLE tenant_status (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    changed_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id),
    CONSTRAINT ck_tenant_status CHECK (status IN ('ACTIVE', 'SUSPENDED'))
) ENGINE = InnoDB;
