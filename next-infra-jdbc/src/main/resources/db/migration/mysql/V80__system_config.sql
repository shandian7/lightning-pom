-- V80: typed platform settings (M11-2, T264).
CREATE TABLE system_config (
    config_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    config_value VARCHAR(512) NOT NULL COLLATE utf8mb4_bin,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (config_key)
) ENGINE = InnoDB;

INSERT INTO audit_action (code) VALUES ('system.config.update');
