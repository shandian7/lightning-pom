-- V146: a refusal by the machine is a failure reason of its own.
--
-- The command channel maps a refused command to FAILED with `failure_reason = POLICY_REFUSED:<code>`, and to
-- AGENT_POLICY_UNSUPPORTED when the machine never advertised exec.policy. The CHECK on the row still only
-- allowed the four transport reasons, so a real refusal would have failed the UPDATE and left the run
-- hanging in RUNNING - a column that answered "still running" for a command the machine had already
-- refused. Widening the reason and extending the CHECK closes it.
--
-- Same shape as V28: SQLite cannot alter a CHECK in place, so the table is rebuilt under its own name and
-- both indexes come back. A rebuild that forgot an index would leave every listing paying a scan.
--
-- The CHECK stays one line on purpose: BoundedColumnInventoryTest reads constraints line by line.

ALTER TABLE command_run RENAME TO command_run_pre_v146;

CREATE TABLE command_run (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    actor VARCHAR(64) NOT NULL,
    command_id VARCHAR(64) NOT NULL,
    script_id VARCHAR(36) NULL,
    status VARCHAR(16) NOT NULL,
    failure_reason VARCHAR(64) NULL,
    exit_code INT NULL,
    stdout_sha256 VARCHAR(64) NULL,
    stdout_bytes INT NOT NULL DEFAULT 0,
    stderr_sha256 VARCHAR(64) NULL,
    stderr_bytes INT NOT NULL DEFAULT 0,
    truncated BOOLEAN NOT NULL DEFAULT 0,
    output_incomplete BOOLEAN NOT NULL DEFAULT 0,
    environment_dropped BOOLEAN NOT NULL DEFAULT FALSE,
    policy_id VARCHAR(64) NULL,
    cwd_root_id VARCHAR(36) NULL,
    cwd_relative VARCHAR(1024) NULL,
    env_names TEXT NULL,
    env_sha256 VARCHAR(64) NULL,
    refusal_code VARCHAR(64) NULL,
    refusal_field VARCHAR(256) NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    started_at_epoch_millis BIGINT NULL,
    finished_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_command_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'ABORTED', 'TIMED_OUT')),
    CONSTRAINT ck_command_run_failure CHECK ((status = 'FAILED' AND (failure_reason IN ('EXIT_CODE', 'RESULT_LOST', 'AGENT_UNREACHABLE', 'ERROR', 'AGENT_POLICY_UNSUPPORTED') OR failure_reason LIKE 'POLICY\_REFUSED:%' ESCAPE '\')) OR (status <> 'FAILED' AND failure_reason IS NULL)),
    CONSTRAINT ck_command_run_terminal CHECK (
        (status IN ('SUCCEEDED', 'FAILED', 'ABORTED', 'TIMED_OUT') AND finished_at_epoch_millis IS NOT NULL)
        OR (status IN ('QUEUED', 'RUNNING') AND finished_at_epoch_millis IS NULL)
    )
);

INSERT INTO command_run (
    tenant_id, id, agent_id, actor, command_id, script_id, status, failure_reason, exit_code,
    stdout_sha256, stdout_bytes, stderr_sha256, stderr_bytes, truncated, output_incomplete,
    environment_dropped, policy_id, cwd_root_id, cwd_relative, env_names, env_sha256,
    refusal_code, refusal_field, created_at_epoch_millis, started_at_epoch_millis, finished_at_epoch_millis)
SELECT tenant_id, id, agent_id, actor, command_id, script_id, status, failure_reason, exit_code,
       stdout_sha256, stdout_bytes, stderr_sha256, stderr_bytes, truncated, output_incomplete,
       environment_dropped, policy_id, cwd_root_id, cwd_relative, env_names, env_sha256,
       refusal_code, refusal_field, created_at_epoch_millis, started_at_epoch_millis, finished_at_epoch_millis
FROM command_run_pre_v146;

DROP TABLE command_run_pre_v146;

CREATE INDEX idx_command_run_agent ON command_run (tenant_id, agent_id, created_at_epoch_millis);
CREATE INDEX idx_command_run_script ON command_run (tenant_id, script_id, created_at_epoch_millis);
