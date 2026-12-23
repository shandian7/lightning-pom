-- V121: persist the exact targets selected for each release rollback.

CREATE TABLE build_release_rollback_target (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    rollback_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    target_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, rollback_id, target_id),
    CONSTRAINT fk_build_release_rollback_target_rollback
        FOREIGN KEY (tenant_id, rollback_id)
        REFERENCES build_release_rollback (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_build_release_rollback_target_release
        FOREIGN KEY (tenant_id, target_id)
        REFERENCES build_release (tenant_id, id) ON DELETE RESTRICT
);
