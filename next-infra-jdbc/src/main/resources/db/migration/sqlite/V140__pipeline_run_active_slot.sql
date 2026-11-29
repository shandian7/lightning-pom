-- V140: restore the v2 concurrency-slot guard without collapsing maxActiveRuns back to one.
--
-- V137 dropped uq_pipeline_run_key_active because active_slot was a generated column that was always 1
-- for an active v2 run: keeping the key would have refused the second admitted run. The column is now a
-- real slot number assigned when a QUEUED run is claimed (lowest free slot for its concurrency key), so
-- the unique key can return as a database-level guard against two instances claiming the same slot.

ALTER TABLE pipeline_run DROP COLUMN active_slot;
ALTER TABLE pipeline_run ADD COLUMN active_slot INTEGER NULL;

-- Runs that were already active keep distinct slots; without this backfill they would all be NULL and
-- the new index would not see them.
UPDATE pipeline_run
SET active_slot = ranked.slot_no
FROM (
    SELECT tenant_id, id,
           ROW_NUMBER() OVER (
               PARTITION BY tenant_id, concurrency_key
               ORDER BY created_at_epoch_millis, id
           ) AS slot_no
    FROM pipeline_run
    WHERE definition_format_version = 2
      AND status IN ('RUNNING', 'PAUSED', 'CANCELLING')
) AS ranked
WHERE ranked.tenant_id = pipeline_run.tenant_id
  AND ranked.id = pipeline_run.id;

CREATE UNIQUE INDEX uq_pipeline_run_key_active
    ON pipeline_run (tenant_id, concurrency_key, active_slot);
