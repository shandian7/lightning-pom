-- V91: SVN repository rows (M13b-1, T281).
--
-- The table keeps its historical name so every build configuration reference and every existing row keeps
-- working. A row now names its protocol in kind; the original git columns are nullable because an SVN row
-- fills the svn_* set instead, and the shape CHECK makes "one protocol, its own fields" a fact the engine
-- holds rather than a convention the adapter remembers. The SVN secret is the same AES-GCM envelope as the
-- git secret; there is no second key and no plaintext column for either protocol.
--
-- uq_git_repository_url stays exactly as V47 wrote it (the git key); the new SVN key is a second unique index,
-- because a NULL url is allowed in both dialects and a single index cannot name both protocols' addresses.
-- The trust anchor is optional here; M13b-4 decides how it is used, this slice only records it without ever
-- reading a secret back.

ALTER TABLE git_repository
    MODIFY url VARCHAR(512) NULL COLLATE utf8mb4_bin,
    MODIFY username VARCHAR(128) NULL COLLATE utf8mb4_bin,
    MODIFY secret_ciphertext TEXT NULL,
    MODIFY key_version INTEGER NULL;

-- One ADD COLUMN per statement: SchemaParityTest reads the cumulative shape line by line and would miss
-- the new columns if they rode in the multiline ALTER above.
ALTER TABLE git_repository ADD COLUMN kind VARCHAR(8) NOT NULL DEFAULT 'GIT' COLLATE utf8mb4_bin;
ALTER TABLE git_repository ADD COLUMN svn_url VARCHAR(512) NULL COLLATE utf8mb4_bin;
ALTER TABLE git_repository ADD COLUMN svn_username VARCHAR(128) NULL COLLATE utf8mb4_bin;
ALTER TABLE git_repository ADD COLUMN svn_secret_ciphertext TEXT NULL;
ALTER TABLE git_repository ADD COLUMN svn_key_version INTEGER NULL;
ALTER TABLE git_repository ADD COLUMN svn_trust_anchor TEXT NULL;

ALTER TABLE git_repository
    ADD CONSTRAINT ck_git_repository_kind CHECK (kind IN ('GIT', 'SVN')),
    ADD CONSTRAINT ck_git_repository_svn_key_version CHECK (svn_key_version IS NULL OR svn_key_version >= 1),
    ADD CONSTRAINT ck_git_repository_shape CHECK (
        (kind = 'GIT' AND url IS NOT NULL AND username IS NOT NULL AND secret_ciphertext IS NOT NULL
            AND key_version IS NOT NULL AND svn_url IS NULL AND svn_username IS NULL
            AND svn_secret_ciphertext IS NULL AND svn_key_version IS NULL AND svn_trust_anchor IS NULL)
        OR
        (kind = 'SVN' AND svn_url IS NOT NULL AND svn_username IS NOT NULL
            AND svn_secret_ciphertext IS NOT NULL AND svn_key_version IS NOT NULL
            AND url IS NULL AND username IS NULL AND secret_ciphertext IS NULL AND key_version IS NULL)
    );

CREATE UNIQUE INDEX uq_git_repository_svn_url ON git_repository (tenant_id, svn_url);
