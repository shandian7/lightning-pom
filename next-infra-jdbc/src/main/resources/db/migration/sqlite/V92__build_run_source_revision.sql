-- V92: SVN revision history and checkout depth (M13b-3, T283). The same two nullable columns as MySQL;
-- SQLite can ADD COLUMN with a CHECK, so no table rebuild is needed. The depth CHECK deliberately omits
-- "IS NULL": a NULL CHECK result is accepted by SQLite, which is the git/old-row shape.
--
-- source_revision is the numeric SVN revision a run checked out. git rows leave it NULL and keep commit_sha,
-- so a history reader can tell which fact the row carries without a second discriminator.

ALTER TABLE build_run ADD COLUMN source_revision BIGINT NULL
    CHECK (source_revision IS NULL OR source_revision >= 1);
ALTER TABLE git_repository ADD COLUMN svn_depth VARCHAR(16) NULL
    CHECK (svn_depth IN ('empty', 'files', 'immediates', 'infinity'));
