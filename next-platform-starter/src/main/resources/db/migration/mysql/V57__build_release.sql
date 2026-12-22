-- V57: one row per release attempt (roadmap M7-8b, T234).
--
-- A release is the second hop of decision 4: the artifacts stay on the runner, the control plane pulls
-- them over the file frames into its spool, and pushes each one to a managed agent. The row is the state
-- machine's storage, not the artifacts' - it names which run was shipped, where it went, which scripts
-- guarded it, and how it ended.
--
-- running_run_id is the derived half of "one release at a time per run": it holds the run id while the
-- row is RUNNING and becomes NULL on the terminal write. The unique index over (tenant_id, running_run_id)
-- is the rule; MySQL and SQLite both treat NULLs as distinct, so a history of finished releases does not
-- collide. The column exists because INSERT ... SELECT WHERE NOT EXISTS is a read and a write that two
-- concurrent requests can both pass.
--
-- The run reference is held by the engine for the same reason V51 holds the configuration one: a release
-- without its run is history nobody can read. There is deliberately no key from pre/post_script_id to
-- script: a release is evidence of what was asked, and deleting a script later must not rewrite or refuse
-- that history. The ids are validated by the use case at start and by nothing else.
--
-- failure_reason is the platform's code (RUNNER_LOST, MANIFEST_MISSING, PULL_FAILED, PUSH_FAILED,
-- PRE_SCRIPT_FAILED, POST_SCRIPT_FAILED, TARGET_UNREACHABLE, INTERNAL); failure_detail is bounded prose
-- for the operator. artifact_count/artifact_bytes are what actually landed on the target, so a failed
-- release still says how far it got.
--
-- Two verbs join the vocabulary: the operator's request and the outcome.

CREATE TABLE build_release (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    config_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    running_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    target_agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    root_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    target_path VARCHAR(512) NOT NULL COLLATE utf8mb4_bin,
    replace_existing BOOLEAN NOT NULL DEFAULT FALSE,
    pre_script_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    post_script_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    requested_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    requested_at_epoch_millis BIGINT NOT NULL,
    finished_at_epoch_millis BIGINT NULL,
    artifact_count INTEGER NOT NULL DEFAULT 0,
    artifact_bytes BIGINT NOT NULL DEFAULT 0,
    failure_reason VARCHAR(64) NULL COLLATE utf8mb4_bin,
    failure_detail VARCHAR(256) NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_release_status CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_build_release_count CHECK (artifact_count >= 0),
    CONSTRAINT fk_build_release_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES build_run (tenant_id, id) ON DELETE RESTRICT
);

CREATE UNIQUE INDEX uq_build_release_running ON build_release (tenant_id, running_run_id);
CREATE INDEX idx_build_release_run ON build_release (tenant_id, run_id, requested_at_epoch_millis);

INSERT INTO audit_action (code) VALUES
    ('build.release.start'),
    ('build.release.finish');
