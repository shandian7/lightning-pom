-- V56: a build run names the commit it built, and a skipped run has its own terminal (T232, roadmap M7-7).
--
-- commit_sha is what the next automatic start compares the branch head against, so the history answers
-- "which commit did this run build" instead of leaving the comparison to a local file on whichever runner
-- happened to run last. It is nullable because a failure before the clone completed has no commit to name.
--
-- UP_TO_DATE joins the state CHECK in the same version as the Java enum: BoundedColumnInventoryTest compares
-- the two lists in both dialects, so adding the constant without widening this list reddens the gate.
--
-- new_commit_only is the configuration's filter for automatic triggers; a manual start ignores it, because an
-- operator asking for a run is not a timer to be suppressed.

ALTER TABLE build_run ADD COLUMN commit_sha VARCHAR(64) NULL;

ALTER TABLE build_run DROP CHECK ck_build_run_status;
ALTER TABLE build_run ADD CONSTRAINT ck_build_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'UP_TO_DATE'));

ALTER TABLE build_config ADD COLUMN new_commit_only BOOLEAN NOT NULL DEFAULT FALSE;
