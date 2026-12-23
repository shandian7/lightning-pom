-- V80: typed platform settings (M11-2, T264).
CREATE TABLE system_config (
    config_key VARCHAR(64) NOT NULL,
    config_value VARCHAR(512) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (config_key)
);

INSERT INTO audit_action (code) VALUES ('system.config.update');
