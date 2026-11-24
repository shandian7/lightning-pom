-- V65: asynchronous command and script runs (roadmap D4).
--
-- The row is written before the machine is asked, so a deployment that dies in the gap leaves a QUEUED row
-- that says the truth. The request answers 202 with this id; the terminal state is a fact, not an HTTP 504.
-- The digest and byte count are the command channel's summary, not the output text: the digest boundary is
-- unchanged. A terminal row is evidence and is never updated again; the store's finish is compare-and-set on
-- "not terminal yet", the same shape build_run uses.
--
-- Retention is the build domain's seven-day window. The collect rides on create, the same way the abort
-- instruction store evicts on request: there is no scheduler for command history.

CREATE TABLE command_run (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    actor VARCHAR(64) NOT NULL,
    command_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    script_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL,
    failure_reason VARCHAR(32) NULL,
    exit_code INT NULL,
    stdout_sha256 VARCHAR(64) NULL,
    stdout_bytes INT NOT NULL DEFAULT 0,
    stderr_sha256 VARCHAR(64) NULL,
    stderr_bytes INT NOT NULL DEFAULT 0,
    truncated BOOLEAN NOT NULL DEFAULT 0,
    output_incomplete BOOLEAN NOT NULL DEFAULT 0,
    created_at_epoch_millis BIGINT NOT NULL,
    started_at_epoch_millis BIGINT NULL,
    finished_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_command_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'ABORTED', 'TIMED_OUT')),
    CONSTRAINT ck_command_run_failure CHECK (
        (status = 'FAILED' AND failure_reason IN ('EXIT_CODE', 'RESULT_LOST', 'AGENT_UNREACHABLE', 'ERROR'))
        OR (status <> 'FAILED' AND failure_reason IS NULL)
    ),
    CONSTRAINT ck_command_run_terminal CHECK (
        (status IN ('SUCCEEDED', 'FAILED', 'ABORTED', 'TIMED_OUT') AND finished_at_epoch_millis IS NOT NULL)
        OR (status IN ('QUEUED', 'RUNNING') AND finished_at_epoch_millis IS NULL)
    )
) ENGINE = InnoDB;

CREATE INDEX idx_command_run_agent ON command_run (tenant_id, agent_id, created_at_epoch_millis);
CREATE INDEX idx_command_run_script ON command_run (tenant_id, script_id, created_at_epoch_millis);