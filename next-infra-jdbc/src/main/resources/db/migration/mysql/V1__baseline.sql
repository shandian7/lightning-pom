-- LightningPom baseline schema, MySQL 8.0+ (cluster / multi-tenant delivery).
--
-- Column layout must stay identical to db/migration/sqlite/V1__baseline.sql; SchemaParityTest fails
-- the build when the two drift apart.
--
-- Identity, digest and hash columns are utf8mb4_bin on purpose. MySQL's default collation is
-- case-insensitive, which would make two enrollment digests differing only in letter case collide on
-- the primary key and make "WHERE digest = ?" match the wrong row. Descriptive columns keep the
-- server default so name searches stay case-insensitive.

CREATE TABLE tenant (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    display_name VARCHAR(128) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB;

CREATE TABLE enrollment_code (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    digest VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    agent_name VARCHAR(64) NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    expires_at_epoch_millis BIGINT NOT NULL,
    redeemed_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, digest)
) ENGINE = InnoDB;

CREATE TABLE audit_event (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    seq BIGINT NOT NULL,
    event_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    actor VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    action VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    target VARCHAR(256) NOT NULL,
    detail VARCHAR(2048) NOT NULL,
    occurred_at_epoch_millis BIGINT NOT NULL,
    prev_hash VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    hash VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, seq)
) ENGINE = InnoDB;

CREATE INDEX idx_audit_event_occurred ON audit_event (occurred_at_epoch_millis);
CREATE INDEX idx_enrollment_code_expiry ON enrollment_code (expires_at_epoch_millis);
