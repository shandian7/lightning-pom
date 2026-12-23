-- V22: the script library's append-only execution history (roadmap M3, the execution slice).
--
-- A run row answers "what happened to this script on this machine", not "what did it print": the output
-- stays behind the command channel's digest boundary. The body is not copied here either - the library's
-- own column is its one version, and a copy would be a second one that can disagree.
--
-- No UPDATE and no DELETE: a run happened or it did not, and a history an operator can rewrite is not
-- evidence. The status is constrained by the engine for the same reason every other short vocabulary is -
-- a value outside the enum must be refused by the table, not discovered when a reader calls valueOf.
--
-- The command id is the handle the existing command routes already understand, so a history row can be
-- followed to the running mirror and the abort instruction without a second id space.

CREATE TABLE script_run (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    script_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    command_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    actor VARCHAR(64) NOT NULL,
    started_at_epoch_millis BIGINT NOT NULL,
    exit_code INT NULL,
    status VARCHAR(16) NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_script_run_status CHECK (status IN ('COMPLETED', 'FAILED', 'ABORTED', 'TIMED_OUT'))
) ENGINE = InnoDB;

CREATE INDEX idx_script_run_script ON script_run (tenant_id, script_id, started_at_epoch_millis);
