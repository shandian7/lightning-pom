package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Outcome of a dispatched command. Only digests and sizes travel back by default; full output is a
 * separate, explicitly requested transfer.
 *
 * <p>{@code outputIncomplete} is the honesty flag between "the command printed nothing" and "the control
 * plane never saw the end of what it printed": a grandchild that keeps the pipe's write end open can hold
 * the reader past the join deadline, and what was captured up to then is real but its completeness is
 * unknown. The digest then covers a prefix the reader cannot vouch for, which is a different fact from
 * {@code truncated} - that one means the output was longer than the cap and says so with certainty.
 */
public record CommandResult(
        String commandId,
        Integer exitCode,
        OpaqueBytes stdoutSha256,
        int stdoutBytes,
        OpaqueBytes stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean timedOut,
        boolean outputIncomplete) {

    public static final OpaqueBytes EMPTY_SHA256 =
            OpaqueBytes.fromHex("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");

    /** {@code exitCode} is nullable on purpose: an aborted or timed-out command has no exit status. */
    public CommandResult {
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(stdoutSha256, "stdoutSha256");
        Objects.requireNonNull(stderrSha256, "stderrSha256");
    }
}
