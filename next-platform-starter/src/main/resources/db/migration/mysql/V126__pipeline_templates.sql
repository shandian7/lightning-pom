-- V126: reusable pipeline templates scoped to one tenant.

CREATE TABLE pipeline_template (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    description VARCHAR(512) NOT NULL DEFAULT '',
    template_version INTEGER NOT NULL DEFAULT 1,
    stages_json LONGTEXT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    deleted_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_template_name UNIQUE (tenant_id, name),
    CONSTRAINT ck_pipeline_template_version CHECK (template_version >= 1)
) ENGINE = InnoDB;

INSERT INTO audit_action (code) VALUES ('pipeline.template.create');
INSERT INTO audit_action (code) VALUES ('pipeline.template.update');
INSERT INTO audit_action (code) VALUES ('pipeline.template.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.template.instantiate');
