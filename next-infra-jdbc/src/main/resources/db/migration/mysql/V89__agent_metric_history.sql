-- V89: T277 -- the two tables of the machine metric history (roadmap M13a-1).
--
-- agent_metric_sample is the raw 30-second sample: one row per machine per instant. The unique index over
-- (tenant_id, agent_id, sampled_at) is what makes a reconnect's duplicate a no-op rather than a second
-- copy of the same fact; it also serves the read's (tenant, agent, time) access path, so no second index is
-- created. Rows are retained for the deployment's raw window by the later cleanup slice.
--
-- agent_metric_rollup is the 5-minute bucket, one row per machine per bucket per metric. It is created here
-- with the slice that first writes raw samples, because the two tables are one schema decision; the write
-- side that aggregates into it arrives in M13a-2. The primary key is the bucket identity; max is kept for
-- spikes, count for telling "no data" from "zero".
--
-- No foreign key to agent: history outlives a revoked machine until its retention window ends, and a key to
-- the roster would either cascade (deleting evidence) or refuse the cleanup of an old machine.

CREATE TABLE agent_metric_sample (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    sampled_at_epoch_millis BIGINT NOT NULL,
    cpu_percent DOUBLE NOT NULL,
    load1 DOUBLE NOT NULL,
    load5 DOUBLE NOT NULL,
    load15 DOUBLE NOT NULL,
    memory_total_bytes BIGINT NOT NULL,
    memory_used_bytes BIGINT NOT NULL,
    disk_total_bytes BIGINT NOT NULL,
    disk_used_bytes BIGINT NOT NULL,
    process_count INT NOT NULL,
    PRIMARY KEY (tenant_id, id)
);

CREATE UNIQUE INDEX uq_agent_metric_sample_time
    ON agent_metric_sample (tenant_id, agent_id, sampled_at_epoch_millis);

CREATE TABLE agent_metric_rollup (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    bucket_start_epoch_millis BIGINT NOT NULL,
    metric VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    avg_value DOUBLE NOT NULL,
    max_value DOUBLE NOT NULL,
    min_value DOUBLE NOT NULL,
    sample_count INT NOT NULL,
    PRIMARY KEY (tenant_id, agent_id, bucket_start_epoch_millis, metric),
    CONSTRAINT ck_agent_metric_rollup_metric CHECK (metric IN ('CPU', 'LOAD1', 'LOAD5', 'LOAD15', 'MEMORY', 'DISK', 'PROCESS_COUNT'))
);
