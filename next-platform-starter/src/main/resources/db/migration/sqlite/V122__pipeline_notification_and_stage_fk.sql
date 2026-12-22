-- V122: distinguish a claimed notification attempt from a submitted send. A composite tenant-scoped foreign key
-- cannot use SET NULL directly because tenant_id is part of the child's primary key, so the equivalent history
-- detachment is performed by a BEFORE DELETE trigger while the composite foreign key remains enforced.

ALTER TABLE pipeline_notification_delivery
    ADD COLUMN send_started_at_epoch_millis BIGINT NULL;

CREATE TRIGGER trg_pipeline_stage_definition_history_detach
BEFORE DELETE ON pipeline_stage_definition
BEGIN
    UPDATE pipeline_stage_run
    SET stage_definition_id = NULL
    WHERE tenant_id = OLD.tenant_id AND stage_definition_id = OLD.id;
END;
