-- V55: scheduled builds (T231, roadmap M7-7). See the SQLite dialect for the design notes.
ALTER TABLE build_config ADD COLUMN schedule_cron VARCHAR(128) NULL COLLATE utf8mb4_bin;

CREATE TABLE build_schedule (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    config_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    next_fire_at_epoch_millis BIGINT NOT NULL,
    lease_owner VARCHAR(64) NULL COLLATE utf8mb4_bin,
    leased_until_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, config_id),
    CONSTRAINT fk_build_schedule_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE INDEX idx_build_schedule_next_fire ON build_schedule (next_fire_at_epoch_millis);
