-- V12: the PostgreSQL twin of V162. The dataset column set matches the MySQL/SQLite migrations; pgvector keeps the
-- embedding in vector(256) and the existing HNSW index is untouched.
CREATE TABLE kb_dataset (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  name varchar(200) NOT NULL,
  description varchar(500),
  top_k int NOT NULL DEFAULT 5,
  score_threshold double precision NOT NULL DEFAULT 0.30,
  status varchar(16) NOT NULL DEFAULT 'ACTIVE',
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id, id),
  CONSTRAINT ck_kb_dataset_status CHECK (status in ('ACTIVE','ARCHIVED')),
  CONSTRAINT ck_kb_dataset_top_k CHECK (top_k between 1 and 50),
  CONSTRAINT ck_kb_dataset_threshold CHECK (score_threshold >= 0 and score_threshold <= 1)
);
CREATE INDEX idx_kb_dataset_tenant ON kb_dataset (tenant_id, status, updated_at_epoch_millis);

ALTER TABLE kb_document ADD COLUMN dataset_id varchar(36);
CREATE INDEX idx_kb_document_dataset ON kb_document (tenant_id, dataset_id, created_at_epoch_millis);

ALTER TABLE kb_chunk ADD COLUMN dataset_id varchar(36);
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
)
ON CONFLICT DO NOTHING;

UPDATE kb_document d
SET dataset_id = '00000000-0000-0000-0000-000000000001'
WHERE d.dataset_id IS NULL;

UPDATE kb_chunk c
SET dataset_id = d.dataset_id
FROM kb_document d
WHERE d.tenant_id = c.tenant_id
  AND d.id = c.document_id
  AND c.dataset_id IS NULL;

INSERT INTO audit_action (code) VALUES ('kb.dataset.create') ON CONFLICT DO NOTHING;
INSERT INTO audit_action (code) VALUES ('kb.dataset.update') ON CONFLICT DO NOTHING;
INSERT INTO audit_action (code) VALUES ('kb.dataset.delete') ON CONFLICT DO NOTHING;

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no)
VALUES ('kb', 'PAGE', NULL, '#/kb', 'menu.kb', NULL, 7)
ON CONFLICT DO NOTHING;

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tr.tenant_id, tr.id, 'kb' FROM tenant_role tr
ON CONFLICT DO NOTHING;

INSERT INTO platform_role_template_action (template_id, action)
VALUES ('00000000-0000-0000-0000-000000000001', 'USE_KB_SEARCH') ON CONFLICT DO NOTHING;
INSERT INTO platform_role_template_action (template_id, action)
VALUES ('00000000-0000-0000-0000-000000000002', 'USE_KB_SEARCH') ON CONFLICT DO NOTHING;
INSERT INTO platform_role_template_action (template_id, action)
VALUES ('00000000-0000-0000-0000-000000000003', 'USE_KB_SEARCH') ON CONFLICT DO NOTHING;
INSERT INTO platform_role_template_action (template_id, action)
VALUES ('00000000-0000-0000-0000-000000000001', 'MANAGE_KB') ON CONFLICT DO NOTHING;

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tr.tenant_id, tr.id, 'USE_KB_SEARCH'
FROM tenant_role tr
WHERE tr.slug IN ('owner', 'operator', 'observer')
ON CONFLICT DO NOTHING;

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tr.tenant_id, tr.id, 'MANAGE_KB'
FROM tenant_role tr
WHERE tr.slug = 'owner'
ON CONFLICT DO NOTHING;

UPDATE tenant_member_rbac SET version = version + 1;
