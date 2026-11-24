-- V106: the upgrade job shell (upgrade centre P2). One row per attempt, platform or agent.
--
-- The per-agent ledger (V103 agent_upgrade) and the platform precheck ledger (V82 system_upgrade_check)
-- stay exactly as they are: they are the detail. This table is the progress face - one job, a stage, a
-- percentage - so the UI polls one row per attempt instead of folding two ledgers. Nothing here executes
-- anything; the executor is a later batch and writes stages through the same store.
CREATE TABLE upgrade_job (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    target VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    from_version VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    to_version VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    stage VARCHAR(24) NOT NULL COLLATE utf8mb4_bin,
    percent INT NOT NULL DEFAULT 0,
    detail VARCHAR(512) NOT NULL COLLATE utf8mb4_bin,
    package_name VARCHAR(255) NOT NULL COLLATE utf8mb4_bin,
    package_sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_upgrade_job_target CHECK (target IN ('PLATFORM', 'AGENT')),
    CONSTRAINT ck_upgrade_job_stage CHECK (stage IN ('PENDING', 'DOWNLOADING', 'VERIFYING', 'STAGED', 'APPLYING', 'SWAPPING', 'HEALTH_CHECK', 'SUCCEEDED', 'FAILED', 'ROLLED_BACK', 'CANCELLED'))
) ENGINE = InnoDB;

CREATE INDEX idx_upgrade_job_target_time
    ON upgrade_job (target, updated_at_epoch_millis DESC);
CREATE INDEX idx_upgrade_job_tenant
    ON upgrade_job (tenant_id, updated_at_epoch_millis DESC);
