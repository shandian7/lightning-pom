-- V92: SVN revision history and checkout depth (M13b-3, T283).
--
-- The run row gains the SVN revision it checked out; git keeps using commit_sha. The repository row gains
-- the checkout depth because it is a connection shape, not a per-run fact: the same URL/sub-path is one
-- identity for the new-commit comparison. depth is nullable for git rows and for old SVN rows, where the
-- checkout uses infinity.
--
-- source_revision is a BIGINT rather than a string: SVN revisions are monotonically increasing integers,
-- and a revision that cannot be parsed is not a revision this build can claim. The CHECK is range-based;
-- BoundedColumnInventoryTest does not treat an integer as a width-bearing column.

ALTER TABLE build_run ADD COLUMN source_revision BIGINT NULL;
ALTER TABLE git_repository ADD COLUMN svn_depth VARCHAR(16) NULL COLLATE utf8mb4_bin;

ALTER TABLE build_run
    ADD CONSTRAINT ck_build_run_source_revision CHECK (source_revision IS NULL OR source_revision >= 1);
ALTER TABLE git_repository
    ADD CONSTRAINT ck_git_repository_svn_depth CHECK (svn_depth IN ('empty', 'files', 'immediates', 'infinity'));
