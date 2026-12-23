package com.lightningpom.core.build;

/**
 * How one release step ended.
 *
 * <p>Steps are written when they end, never when they start; a step that is still running has no row. That
 * keeps the log a record of facts rather than a half-updated picture, and it is why there is no
 * {@code RUNNING} value: the target row already carries its own start time.
 *
 * <p>{@link #SKIPPED} is not a failure. It says the step was configured away (no pre script, no post
 * script), so a reader does not have to infer "nothing was logged" from an absent row.
 */
public enum BuildReleaseStepStatus {
    SUCCEEDED,
    FAILED,
    SKIPPED
}
