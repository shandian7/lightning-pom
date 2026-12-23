-- V89: T277 -- the two tables of the machine metric history (roadmap M13a-1). This half explains the
-- shape SQLite forces; the MySQL half states the same tables, keys and CHECK.
--
-- agent_metric_sample is one row per machine per 30-second instant. The unique index over
-- (tenant_id, agent_id, sampled_at) is the idempotency rule for a reconnect's duplicate and the read's
-- access path, so no second index is created.
--
-- agent_metric_rollup is the 5-minute bucket, one row per machine per bucket per metric; the write side that
-- aggregates into it arrives in M13a-2. The primary key is the bucket identity. max is kept for spikes and
-- count for telling "no data" from "zero".
--
-- No foreign key to agent: SQLite would need the triggers the other tenant tables have, and history must
-- outlive a revoked machine until its retention window ends.

CREATE TABLE agent_metric_sample (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    sampled_at_epoch_millis BIGINT NOT NULL,
    cpu_percent DOUBLE NOT NULL,
    load1 DOUBLE NOT NULL,
    load5 DOUBLE NOT NULL,
    load15 DOUBLE NOT NULL,
    memory_total_bytes BIGINT NOT NULL,
    memory_used_bytes BIGINT NOT NULL,
    disk_total_bytes BIGINT NOT NULL,
    disk_used_bytes BIGINT NOT NULL,
    process_count INTEGER NOT NULL,
    PRIMARY KEY (tenant_id, id)
);

CREATE UNIQUE INDEX uq_agent_metric_sample_time
    ON agent_metric_sample (tenant_id, agent_id, sampled_at_epoch_millis);

CREATE TABLE agent_metric_rollup (
    tenant_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    bucket_start_epoch_millis BIGINT NOT NULL,
    metric VARCHAR(16) NOT NULL,
    avg_value DOUBLE NOT NULL,
    max_value DOUBLE NOT NULL,
    min_value DOUBLE NOT NULL,
    sample_count INTEGER NOT NULL,
    PRIMARY KEY (tenant_id, agent_id, bucket_start_epoch_millis, metric),
    CONSTRAINT ck_agent_metric_rollup_metric CHECK (metric IN ('CPU', 'LOAD1', 'LOAD5', 'LOAD15', 'MEMORY', 'DISK', 'PROCESS_COUNT'))
);
