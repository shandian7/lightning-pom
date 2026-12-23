-- V47: git repository credentials and the repository verbs (T221, roadmap M7-1).
--
-- One row per repository url per tenant. The credential is an envelope this application produced, exactly
-- like the registry table's: there is no plaintext column, and the unique key is the url because that is
-- what a build configuration names. The CHECK is one line on purpose: BoundedColumnInventoryTest reads
-- constraints line by line.
--
-- The two repository verbs join the vocabulary the same way V46 did: since V43 the action column is a
-- foreign key into audit_action, so a new verb is one INSERT per dialect; the engine still refuses a verb
-- Java never declares, and AuditActionVocabularyInventoryTest reads these rows in version order.

CREATE TABLE git_repository (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    url VARCHAR(512) NOT NULL COLLATE utf8mb4_bin,
    username VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    secret_ciphertext TEXT NOT NULL,
    key_version INTEGER NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_git_repository_key_version CHECK (key_version >= 1)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_git_repository_url ON git_repository (tenant_id, url);

INSERT INTO audit_action (code) VALUES
    ('build.repository.create'),
    ('build.repository.delete');
