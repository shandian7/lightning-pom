-- V121: persist the exact targets selected for each release rollback.

CREATE TABLE build_release_rollback_target (
    tenant_id VARCHAR(36) NOT NULL,
    rollback_id VARCHAR(36) NOT NULL,
    target_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (tenant_id, rollback_id, target_id),
    CONSTRAINT fk_build_release_rollback_target_rollback
        FOREIGN KEY (tenant_id, rollback_id)
        REFERENCES build_release_rollback (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_build_release_rollback_target_release
        FOREIGN KEY (tenant_id, target_id)
        REFERENCES build_release (tenant_id, id) ON DELETE RESTRICT
);

CREATE TRIGGER trg_build_release_rollback_target_rollback_insert
BEFORE INSERT ON build_release_rollback_target
WHEN NOT EXISTS (
    SELECT 1 FROM build_release_rollback
    WHERE tenant_id = NEW.tenant_id AND id = NEW.rollback_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_rollback_target.rollback_id points at no rollback row');
END;

CREATE TRIGGER trg_build_release_rollback_target_release_insert
BEFORE INSERT ON build_release_rollback_target
WHEN NOT EXISTS (
    SELECT 1 FROM build_release
    WHERE tenant_id = NEW.tenant_id AND id = NEW.target_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_rollback_target.target_id points at no release target');
END;

CREATE TRIGGER trg_build_release_rollback_target_rollback_delete
BEFORE DELETE ON build_release_rollback
WHEN EXISTS (
    SELECT 1 FROM build_release_rollback_target
    WHERE tenant_id = OLD.tenant_id AND rollback_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_rollback_target rows still name this rollback');
END;

CREATE TRIGGER trg_build_release_rollback_target_release_delete
BEFORE DELETE ON build_release
WHEN EXISTS (
    SELECT 1 FROM build_release_rollback_target
    WHERE tenant_id = OLD.tenant_id AND target_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_rollback_target rows still name this target');
END;
