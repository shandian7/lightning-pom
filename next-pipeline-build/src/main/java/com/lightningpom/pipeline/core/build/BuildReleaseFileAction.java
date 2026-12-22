package com.lightningpom.pipeline.core.build;

/**
 * What a release did to one file on one machine, and therefore what a rollback has to undo.
 *
 * <p>The two states are the whole model of a file-level rollback, and they are decided by whether the file
 * was there before the release:
 *
 * <ul>
 *   <li>{@link #CREATED} - the release brought the file into existence. Undoing it means removing the
 *       file, and there was no old content to keep.
 *   <li>{@link #REPLACED} - the file was there and the release overwrote it. Undoing it means putting the
 *       old content back.
 * </ul>
 *
 * <p>Nothing else is a state. A directory is not a state (a release never snapshots a tree), and a file the
 * release did not touch is not a state (there is nothing to undo).
 */
public enum BuildReleaseFileAction {

    /** The release created the file; a rollback deletes it. */
    CREATED,

    /** The release replaced an existing file; a rollback puts the old content back. */
    REPLACED
}
