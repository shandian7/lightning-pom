package com.lightningpom.core.build;

/**
 * Where one target row of a release stands. Four states, three of them terminal.
 *
 * <p>{@code RUNNING} is written before the target's pre script and covers everything that target does: the
 * script, every artifact's push, and the post script. There is no queue state on purpose - a release is a
 * manual action against a run that already finished, so "asked for" and "started" are the same moment.
 *
 * <p>{@code CANCELLED} is a terminal state the driver writes at a step boundary after an operator asked the
 * batch to stop. It is not a failure: the artifacts that already landed stay on the machine, and the row's
 * delivered counts say how far it got. A target cancelled before its first push has zero delivered bytes.
 *
 * <p>The batch's {@code PARTIAL} belongs to {@link BuildReleaseBatchStatus}; a single target either ends
 * well, fails, or is stopped.
 *
 * <p>A release never outlives its row's terminal: the store's write is a compare-and-set from
 * {@code RUNNING}, so a retried finish cannot overwrite the first answer.
 */
public enum BuildReleaseStatus {
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    /** Whether this is an end state. A terminal row is evidence, not a cursor. */
    public boolean isTerminal() {
        return this != RUNNING;
    }
}
