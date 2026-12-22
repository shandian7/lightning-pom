-- V55: scheduled builds (T231, roadmap M7-7).
--
-- build_config gains an optional five-field cron. The schedule table is the lease: every control-plane
-- instance wakes on the same row, and the conditional claim below it means exactly one of them starts the
-- run; a process that dies stops renewing its lease and the next scan takes the row over after it expires.
--
-- SQLite checks a declared key only on a connection with PRAGMA foreign_keys=ON, so the trigger is the part
-- every connection gets: deleting a configuration takes its schedule with it.
ALTER TABLE build_config ADD COLUMN schedule_cron VARCHAR(128) NULL;

CREATE TABLE build_schedule (
    tenant_id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    next_fire_at_epoch_millis BIGINT NOT NULL,
    lease_owner VARCHAR(64) NULL,
    leased_until_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, config_id),
    CONSTRAINT fk_build_schedule_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id)
);

CREATE INDEX idx_build_schedule_next_fire ON build_schedule (next_fire_at_epoch_millis);

CREATE TRIGGER trg_build_schedule_config_insert BEFORE INSERT ON build_schedule
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_schedule.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_config_schedule_delete AFTER DELETE ON build_config
FOR EACH ROW
BEGIN
    DELETE FROM build_schedule WHERE tenant_id = OLD.tenant_id AND config_id = OLD.id;
END;
