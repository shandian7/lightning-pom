package com.lightningpom.core.build;

import com.lightningpom.protocol.BuildLogChunk;

/**
 * The one terminal of a build session: the command's exit, the machine's refusal to run it because the branch
 * is already built, or the platform's reason no command exit exists.
 *
 * <p>Exactly one of these arrives per open, whatever ended the run. {@code exitCode} and {@code failed} never
 * appear together, the same rule the end frame carries; a listener that is told twice ignores the second
 * answer, and the store's own compare-and-set makes that tolerance cheap.
 */
public interface BuildListener {

    /**
     * One slice of output, in the order the machine wrote it. The gateway keeps the transcript; a listener that
     * only needs the outcome (the run row does) ignores this.
     */
    void chunk(BuildLogChunk chunk);

    /**
     * The build ended.
     *
     * @param exitCode the command's own code, or null when no command exited
     * @param failed the platform's reason code, or null when a command exited or the run was skipped
     * @param logTruncated whether the transcript the platform received is all it accepted, not all printed
     * @param commitSha the head the clone landed on, or null when no clone completed
     * @param sourceRevision the SVN revision the checkout landed on, or null for a git build
     * @param skipped whether the command was deliberately not run because the head was already built
     */
    void ended(
            Integer exitCode,
            String failed,
            boolean logTruncated,
            String commitSha,
            String sourceRevision,
            boolean skipped);

    /**
     * The session carrying the run is gone. The machine's own side stops the work when it sees the session end,
     * so the run is over even though no end frame arrived; the reason is the platform's, not the command's.
     */
    void lost(String reason);
}
