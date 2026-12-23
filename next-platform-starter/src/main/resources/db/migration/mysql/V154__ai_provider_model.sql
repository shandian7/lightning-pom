-- V154: platform-curated AI providers/models and tenant-owned credentials/preferences.
-- The provider and model catalogs are installation-wide. Only keys and model choices carry tenant_id.

CREATE TABLE ai_provider (
    id VARCHAR(36) NOT NULL,
    provider_code VARCHAR(64) NOT NULL,
    name VARCHAR(128) NOT NULL,
    logo_key VARCHAR(200) NULL,
    base_url VARCHAR(500) NOT NULL,
    capabilities TEXT NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_ai_provider_code UNIQUE (provider_code)
);
CREATE INDEX idx_ai_provider_enabled_sort ON ai_provider (enabled, sort_order);

CREATE TABLE ai_model (
    id VARCHAR(36) NOT NULL,
    provider_id VARCHAR(36) NOT NULL,
    model_type VARCHAR(16) NOT NULL,
    model_name VARCHAR(200) NOT NULL,
    display_name VARCHAR(200) NOT NULL,
    default_params TEXT NOT NULL,
    ext_data TEXT NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_ai_model_name UNIQUE (provider_id, model_type, model_name),
    CONSTRAINT ck_ai_model_type CHECK (model_type IN ('CHAT', 'EMBEDDING')),
    CONSTRAINT fk_ai_model_provider FOREIGN KEY (provider_id) REFERENCES ai_provider (id) ON DELETE RESTRICT
);
CREATE INDEX idx_ai_model_provider ON ai_model (provider_id, sort_order);
CREATE INDEX idx_ai_model_type_enabled ON ai_model (model_type, enabled);

CREATE TABLE ai_provider_credential (
    tenant_id VARCHAR(36) NOT NULL,
    provider_id VARCHAR(36) NOT NULL,
    sealed_value TEXT NOT NULL,
    key_version INT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, provider_id),
    CONSTRAINT fk_ai_credential_provider FOREIGN KEY (provider_id) REFERENCES ai_provider (id) ON DELETE RESTRICT
);
CREATE INDEX idx_ai_credential_provider ON ai_provider_credential (provider_id);

CREATE TABLE ai_tenant_model (
    tenant_id VARCHAR(36) NOT NULL,
    model_id VARCHAR(36) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    default_type VARCHAR(16) NULL,
    params_override TEXT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, model_id),
    CONSTRAINT uq_ai_tenant_default_type UNIQUE (tenant_id, default_type),
    CONSTRAINT ck_ai_tenant_default CHECK (
        (is_default = FALSE AND default_type IS NULL)
        OR (is_default = TRUE AND default_type IN ('CHAT', 'EMBEDDING'))
    ),
    CONSTRAINT fk_ai_tenant_model FOREIGN KEY (model_id) REFERENCES ai_model (id) ON DELETE RESTRICT
);
CREATE INDEX idx_ai_tenant_model_model ON ai_tenant_model (model_id);
CREATE INDEX idx_ai_tenant_model_enabled ON ai_tenant_model (tenant_id, enabled);

INSERT INTO audit_action (code) VALUES ('ai.provider.create');
INSERT INTO audit_action (code) VALUES ('ai.provider.update');
INSERT INTO audit_action (code) VALUES ('ai.provider.delete');
INSERT INTO audit_action (code) VALUES ('ai.model.create');
INSERT INTO audit_action (code) VALUES ('ai.model.update');
INSERT INTO audit_action (code) VALUES ('ai.model.delete');
INSERT INTO audit_action (code) VALUES ('ai.credential.put');
INSERT INTO audit_action (code) VALUES ('ai.credential.delete');
INSERT INTO audit_action (code) VALUES ('ai.provider.check');
INSERT INTO audit_action (code) VALUES ('ai.model.preference');

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('ai', 'PAGE', NULL, '#/ai', 'menu.ai', NULL, 12),
    ('ai.provider.write', 'BUTTON', 'ai', NULL, 'menu.ai.provider.write', 'MANAGE_AI_PROVIDERS', 44),
    ('ai.tenant_model.write', 'BUTTON', 'ai', NULL, 'menu.ai.tenantModel.write', 'MANAGE_TENANT_AI_MODELS', 45);

INSERT INTO platform_role_template_action (template_id, action) VALUES
    ('00000000-0000-0000-0000-000000000001', 'USE_AI_CHAT'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_TENANT_AI_MODELS'),
    ('00000000-0000-0000-0000-000000000002', 'USE_AI_CHAT'),
    ('00000000-0000-0000-0000-000000000003', 'USE_AI_CHAT');

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tr.tenant_id, tr.id, 'USE_AI_CHAT' FROM tenant_role tr WHERE tr.slug IN ('owner', 'operator', 'observer');
INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tr.tenant_id, tr.id, 'MANAGE_TENANT_AI_MODELS' FROM tenant_role tr WHERE tr.slug = 'owner';

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tr.tenant_id, tr.id, 'ai' FROM tenant_role tr;
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tr.tenant_id, tr.id, 'ai.tenant_model.write' FROM tenant_role tr WHERE tr.slug = 'owner';

UPDATE tenant_member_rbac SET version = version + 1;
