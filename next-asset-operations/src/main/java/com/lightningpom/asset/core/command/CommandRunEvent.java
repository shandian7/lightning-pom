package com.lightningpom.asset.core.command;

import com.lightningpom.core.command.CommandRunStatus;
import java.time.Instant;

/**
 * One state transition a caller may not have seen yet. The sequence is stable for the life of the row:
 * {@link #QUEUED_SEQUENCE} is the queued row, {@link #DISPATCH_SEQUENCE} the dispatch, {@link #TERMINAL_SEQUENCE}
 * the terminal answer. A poll sends the last sequence it holds as {@code after}, so a dropped connection
 * resumes instead of replaying. The three numbers are defined here once so the producer and the run row's
 * {@code terminalSequence()} cannot drift apart.
 */
public record CommandRunEvent(
        long sequence,
        CommandRunStatus status,
        Instant at,
        Integer exitCode,
        String failureReason,
        String stdoutSha256,
        int stdoutBytes,
        String stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean outputIncomplete) {

    public static final long QUEUED_SEQUENCE = 1L;
    public static final long DISPATCH_SEQUENCE = 2L;
    public static final long TERMINAL_SEQUENCE = 3L;
}
