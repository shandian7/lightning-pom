-- V2: the MCP client registry and the RAG knowledge base. The baseline stays byte-for-byte as released, so an
-- existing PostgreSQL deployment validates it and applies this file; editing V1 would break every installed
-- Flyway checksum. pgvector arrives with the first slice that has a vector column.
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE mcp_client (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  client_id varchar(32) NOT NULL,
  name varchar(128) NOT NULL,
  role varchar(16) NOT NULL,
  token_prefix varchar(16) NOT NULL,
  token_sha256 varchar(64) NOT NULL,
  token_ciphertext varchar(1024) NOT NULL,
  token_key_version int NOT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  revoked_at_epoch_millis bigint,
  last_used_at_epoch_millis bigint,
  PRIMARY KEY (tenant_id, id),
  CONSTRAINT uq_mcp_client_id UNIQUE (tenant_id, client_id),
  CONSTRAINT uq_mcp_client_name UNIQUE (tenant_id, name),
  CONSTRAINT ck_mcp_client_role CHECK ((role in ('OBSERVER','OPERATOR','OWNER')))
);
CREATE INDEX idx_mcp_client_tenant ON mcp_client (tenant_id,created_at_epoch_millis);

CREATE TABLE kb_document (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  title varchar(200) NOT NULL,
  source_type varchar(16) NOT NULL,
  source_ref varchar(200),
  chunk_count int NOT NULL,
  created_by varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  updated_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id, id),
  CONSTRAINT ck_kb_document_source CHECK ((source_type in ('SOP','MANUAL','TICKET')))
);
CREATE INDEX idx_kb_document_tenant ON kb_document (tenant_id,created_at_epoch_millis);

CREATE TABLE kb_chunk (
  tenant_id varchar(36) NOT NULL,
  id varchar(36) NOT NULL,
  document_id varchar(36) NOT NULL,
  ordinal int NOT NULL,
  heading varchar(200),
  content text NOT NULL,
  embedding vector(256) NOT NULL,
  token_count int NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id, id),
  CONSTRAINT fk_kb_chunk_document FOREIGN KEY (tenant_id, document_id)
    REFERENCES kb_document (tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_kb_chunk_document ON kb_chunk (tenant_id,document_id,ordinal);
CREATE INDEX idx_kb_chunk_embedding ON kb_chunk USING hnsw (embedding vector_cosine_ops);
CREATE INDEX idx_kb_chunk_content_fts ON kb_chunk USING gin (to_tsvector('simple', content));

INSERT INTO audit_action (code) VALUES ('ai.invoke');
INSERT INTO audit_action (code) VALUES ('mcp.call');
INSERT INTO audit_action (code) VALUES ('mcp.client.create');
INSERT INTO audit_action (code) VALUES ('mcp.client.revoke');
INSERT INTO audit_action (code) VALUES ('kb.document.create');
INSERT INTO audit_action (code) VALUES ('kb.document.delete');
INSERT INTO audit_action (code) VALUES ('kb.query');
