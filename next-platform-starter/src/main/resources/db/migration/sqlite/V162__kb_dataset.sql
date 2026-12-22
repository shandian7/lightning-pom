-- V162: the SQLite twin of the MySQL dataset migration. SQLite stores embeddings as JSON text; the column set and
-- the seed rows are identical so the parity inventory test keeps both dialects in step.
CREATE TABLE kb_dataset (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    name VARCHAR(200) NOT NULL,
    description VARCHAR(500) NULL,
    top_k INT NOT NULL DEFAULT 5,
    score_threshold REAL NOT NULL DEFAULT 0.30,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_kb_dataset_status CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    CONSTRAINT ck_kb_dataset_top_k CHECK (top_k BETWEEN 1 AND 50),
    CONSTRAINT ck_kb_dataset_threshold CHECK (score_threshold >= 0 AND score_threshold <= 1)
);
CREATE INDEX idx_kb_dataset_tenant ON kb_dataset (tenant_id, status, updated_at_epoch_millis);

ALTER TABLE kb_document ADD COLUMN dataset_id VARCHAR(36) NULL;
CREATE INDEX idx_kb_document_dataset ON kb_document (tenant_id, dataset_id, created_at_epoch_millis);

ALTER TABLE kb_chunk ADD COLUMN dataset_id VARCHAR(36) NULL;
CREATE INDEX idx_kb_chunk_dataset ON kb_chunk (tenant_id, dataset_id);

INSERT INTO kb_dataset (
    tenant_id, id, name, description, top_k, score_threshold, status,
    created_by, created_at_epoch_millis, updated_at_epoch_millis
)
SELECT DISTINCT
    d.tenant_id,
    '00000000-0000-0000-0000-000000000001',
    'Default',
    NULL,
    5,
    0.30,
    'ACTIVE',
    'system',
    0,
    0
FROM kb_document d
WHERE NOT EXISTS (
    SELECT 1 FROM kb_dataset ds
    WHERE ds.tenant_id = d.tenant_id
      AND ds.id = '00000000-0000-0000-0000-000000000001'
);

UPDATE kb_document
SET dataset_id = '00000000-0000-0000-0000-000000000001'
WHERE dataset_id IS NULL
  AND tenant_id IN (
      SELECT tenant_id FROM kb_dataset
      WHERE id = '00000000-0000-0000-0000-000000000001'
  );

UPDATE kb_chunk
SET dataset_id = (
    SELECT d.dataset_id FROM kb_document d
    WHERE d.tenant_id = kb_chunk.tenant_id AND d.id = kb_chunk.document_id
)
WHERE dataset_id IS NULL;

INSERT INTO audit_action (code) VALUES ('kb.dataset.create') ON CONFLICT DO NOTHING;
INSERT INTO audit_action (code) VALUES ('kb.dataset.update') ON CONFLICT DO NOTHING;
INSERT INTO audit_action (code) VALUES ('kb.dataset.delete') ON CONFLICT DO NOTHING;

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no)
VALUES ('kb', 'PAGE', NULL, '#/kb', 'menu.kb', NULL, 7)
ON CONFLICT DO NOTHING;

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tr.tenant_id, tr.id, 'kb' FROM tenant_role tr
WHERE NOT EXISTS (
    SELECT 1 FROM tenant_role_menu m
    WHERE m.tenant_id = tr.tenant_id AND m.role_id = tr.id AND m.menu_code = 'kb'
);

INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000001', 'USE_KB_SEARCH');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000002', 'USE_KB_SEARCH');
INSERT INTO platform_role_template_action (template_id, action) VALUES ('00000000-0000-0000-0000-000000000003', 'USE_KB_SEARCH');

INSERT INTO platform_role_template_action (template_id, action)
SELECT '00000000-0000-0000-0000-000000000001', 'MANAGE_KB'
WHERE NOT EXISTS (
    SELECT 1 FROM platform_role_template_action
    WHERE template_id = '00000000-0000-0000-0000-000000000001' AND action = 'MANAGE_KB'
);

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tr.tenant_id, tr.id, 'USE_KB_SEARCH'
FROM tenant_role tr
WHERE tr.slug IN ('owner', 'operator', 'observer')
  AND NOT EXISTS (
      SELECT 1 FROM tenant_role_action a
      WHERE a.tenant_id = tr.tenant_id AND a.role_id = tr.id AND a.action = 'USE_KB_SEARCH'
  );

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tr.tenant_id, tr.id, 'MANAGE_KB'
FROM tenant_role tr
WHERE tr.slug = 'owner'
  AND NOT EXISTS (
      SELECT 1 FROM tenant_role_action a
      WHERE a.tenant_id = tr.tenant_id AND a.role_id = tr.id AND a.action = 'MANAGE_KB'
  );

UPDATE tenant_member_rbac SET version = version + 1;
