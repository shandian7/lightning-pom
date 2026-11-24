-- V90: T278 -- the daily metric cleanup lease (roadmap M13a-2). This half states the same one-row table;
-- SQLite needs no collation and the primary key is the whole table's identity.
--
-- The row is the lock every control-plane instance tries to take once a day: the conditional update in
-- JdbcMetricHistoryStore claims it only when no unexpired lease is held and the last completed cleanup is
-- older than the due boundary. A process that dies between claim and finish leaves the lease to expire; the
-- next scan takes over, and the late owner's finish is refused by the same owner condition.
--
-- This is not a third history table: no sample or bucket lives here, and a deployment never reads it outside
-- the cleanup path. The migration seeds the one row because a claim against a missing row is a lease nobody
-- can ever take.

CREATE TABLE agent_metric_cleanup (
    id VARCHAR(32) NOT NULL,
    lease_owner VARCHAR(64) NULL,
    leased_until_epoch_millis BIGINT NULL,
    last_cleaned_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (id)
);

INSERT INTO agent_metric_cleanup (id) VALUES ('metrics');
