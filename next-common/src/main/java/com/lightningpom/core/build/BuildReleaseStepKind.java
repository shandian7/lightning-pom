package com.lightningpom.core.build;

/**
 * The named points a release passes through, as the console reads them.
 *
 * <p>{@link #PULL} is the shared first hop: an artifact is pulled from the runner once and then pushed to
 * every target, so its rows carry no target. The other four belong to one target row, which is what makes
 * "where did this machine stop" answerable from the log alone.
 *
 * <p>{@link #PRE_SCRIPT} and {@link #POST_SCRIPT} are written even when the release names no script, with
 * {@link BuildReleaseStepStatus#SKIPPED}: "nothing ran" and "the log lost the step" are different answers.
 *
 * <p>{@link #CAPTURE} is the rollback line of the release itself (M12-4): before the release overwrites a
 * file, the target's old copy is taken, and this step says whether it was there. {@link #DELETE} is the
 * other half of a rollback - putting a file back is a push, removing one the release created is a delete,
 * and the log has to tell the two apart.
 */
public enum BuildReleaseStepKind {
    PRE_SCRIPT,
    PULL,
    /** The old content of one file was taken before the release overwrote it. */
    CAPTURE,
    PUSH,
    /** A file the release created was removed again by a rollback. */
    DELETE,
    POST_SCRIPT,
    FINISH
}
