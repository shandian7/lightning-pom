-- V150: the RAG knowledge base. SQLite has no vector type, so the embedding is stored as a JSON array and the
-- ranker does cosine in the application; the PG twin uses pgvector and HNSW. Column names stay identical so the
-- three dialects remain parity-checkable.
CREATE TABLE kb_document (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    title VARCHAR(200) NOT NULL,
    source_type VARCHAR(16) NOT NULL,
    source_ref VARCHAR(200) NULL,
    chunk_count INT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_kb_document_source CHECK (source_type IN ('SOP', 'MANUAL', 'TICKET'))
);
CREATE INDEX idx_kb_document_tenant ON kb_document (tenant_id, created_at_epoch_millis);

CREATE TABLE kb_chunk (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    document_id VARCHAR(36) NOT NULL,
    ordinal INT NOT NULL,
    heading VARCHAR(200) NULL,
    content TEXT NOT NULL,
    embedding TEXT NOT NULL,
    token_count INT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT fk_kb_chunk_document FOREIGN KEY (tenant_id, document_id)
        REFERENCES kb_document (tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_kb_chunk_document ON kb_chunk (tenant_id, document_id, ordinal);

INSERT INTO audit_action (code) VALUES ('kb.document.create');
INSERT INTO audit_action (code) VALUES ('kb.document.delete');
INSERT INTO audit_action (code) VALUES ('kb.query');
