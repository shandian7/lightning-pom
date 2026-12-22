-- V11: the two enum columns that were left out of the rule the other three already follow.
--
-- V3 put a CHECK on identity_source, on status and on membership role: an out-of-domain value is refused by
-- the engine, at the write, in both dialects. file_transfer.state and file_transfer.direction were the only
-- two columns in the schema whose domain lived solely in a Java enum, and the consequence was measured
-- (HANDOFF §8, item 32): a row holding anything else makes the reader throw, and the advice that catches that
-- throw answers 400 - a request about the platform's own table, refused by naming the caller, with a body that
-- quotes an enum constant nobody sent.
--
-- The rebuild is the shape SQLite forces, not a preference: it has no ALTER TABLE ADD CONSTRAINT. The old table
-- is renamed away and the new one is created under the same name it has always had, so nothing in the schema
-- grows or changes its name at the end of this file - the columns and indexes below are the ones the rest of
-- the tree already accounts for. Both indexes are re-created here, because dropping the old table drops them
-- with it: a rebuild that "succeeds" while silently losing idx_file_transfer_agent would make an agent's own
-- transfer listing pay a scan, and no assertion in the application would ever say so.
--
-- The column list is V6's twelve plus V7's cancel_requested plus V10's progress_at_epoch_millis, and a database
-- that already holds an out-of-domain row fails this migration. That is the point: the copy of the vocabulary
-- in DDL is compared against the Java enums by BoundedColumnInventoryTest and LedgerStateVocabularyInventoryTest,
-- so the two lists cannot disagree quietly, and an existing bad row becomes an operator finding rather than a
-- request that answers 400 to whoever happens to look at that tenant's transfers.

ALTER TABLE file_transfer RENAME TO file_transfer_pre_v11;

CREATE TABLE file_transfer (
    transfer_id VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    direction VARCHAR(16) NOT NULL,
    path_digest VARCHAR(64) NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    state VARCHAR(16) NOT NULL,
    bytes_transferred BIGINT NOT NULL,
    detail VARCHAR(512) NOT NULL,
    opened_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    cancel_requested TEXT NOT NULL DEFAULT '',
    progress_at_epoch_millis INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (transfer_id),
    CONSTRAINT ck_file_transfer_state CHECK (state IN ('IN_FLIGHT', 'COMPLETED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_file_transfer_direction CHECK (direction IN ('PUSH', 'PULL'))
);

INSERT INTO file_transfer (transfer_id, tenant_id, agent_id, direction, path_digest, size_bytes, sha256,
                           state, bytes_transferred, detail, opened_at_epoch_millis,
                           updated_at_epoch_millis, cancel_requested, progress_at_epoch_millis)
SELECT transfer_id, tenant_id, agent_id, direction, path_digest, size_bytes, sha256,
       state, bytes_transferred, detail, opened_at_epoch_millis,
       updated_at_epoch_millis, cancel_requested, progress_at_epoch_millis
FROM file_transfer_pre_v11;

DROP TABLE file_transfer_pre_v11;

CREATE INDEX idx_file_transfer_agent ON file_transfer (tenant_id, agent_id, opened_at_epoch_millis);
CREATE INDEX idx_file_transfer_age ON file_transfer (updated_at_epoch_millis);
