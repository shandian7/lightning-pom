package com.lightningpom.core.build;

/**
 * Where one captured file stands in the rollback that may undo it.
 *
 * <p>The captured row starts {@link #PENDING}, because the release changed the file and nobody has undone
 * that yet. A rollback moves it to {@link #ROLLED_BACK} when the old content is back (or the new file is
 * gone), and to {@link #ROLLBACK_FAILED} when it could not be.
 */
public enum BuildReleaseFileRollbackState {

    /** The release changed this file and nobody has undone it yet. */
    PENDING,

    /** The file is back the way it was before the release. */
    ROLLED_BACK,

    /** The rollback could not put this file back. */
    ROLLBACK_FAILED
}
