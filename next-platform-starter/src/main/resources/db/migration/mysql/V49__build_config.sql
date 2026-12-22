-- V49: build configurations and the config verbs (T223, roadmap M7-3).
--
-- One row per named build configuration per tenant. The repository is a required reference into
-- git_repository (no foreign key on purpose: the delete side answers the reference, see
-- DeleteGitRepositoryUseCase); the command is stored as written and expanded only at run time, the same
-- decision the script table made. The CHECK is one line on purpose: BoundedColumnInventoryTest reads
-- constraints line by line.
--
-- Three config verbs join the vocabulary the way V47/V48 did: one INSERT per dialect since V43.

CREATE TABLE build_config (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    repository_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    branch VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    build_command TEXT NOT NULL,
    artifact_paths VARCHAR(1024) NOT NULL,
    retention_days INTEGER NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_config_retention CHECK (retention_days >= 1)
);

CREATE UNIQUE INDEX uq_build_config_name ON build_config (tenant_id, name);
CREATE INDEX idx_build_config_repository ON build_config (tenant_id, repository_id);

INSERT INTO audit_action (code) VALUES
    ('build.config.create'),
    ('build.config.update'),
    ('build.config.delete');
