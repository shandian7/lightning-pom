package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.command.CommandRunStore;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.UUID;

/**
 * The one way a command run row is closed: a null result means the transport answered without a command result,
 * so no digest and no byte count is written, and a real result contributes its digests, counts and two flags.
 *
 * <p>The script runner and the command run share this shape because they share the row: two copies would let a
 * column drift apart from the store's UPDATE and turn one of the two paths into a writer of half a row.
 */
final class CommandRunTerminal {

    private CommandRunTerminal() {}

    static void finish(
            CommandRunStore runs,
            TenantId tenant,
            UUID runId,
            CommandRunStatus status,
            String failureReason,
            CommandResult result,
            Instant at) {
        String stdout = result == null ? null : result.stdoutSha256().hex();
        String stderr = result == null ? null : result.stderrSha256().hex();
        int stdoutBytes = result == null ? 0 : result.stdoutBytes();
        int stderrBytes = result == null ? 0 : result.stderrBytes();
        boolean truncated = result != null && result.truncated();
        boolean incomplete = result != null && result.outputIncomplete();
        runs.finish(
                tenant,
                runId,
                status,
                failureReason,
                result == null ? null : result.exitCode(),
                stdout,
                stdoutBytes,
                stderr,
                stderrBytes,
                truncated,
                incomplete,
                at);
    }
}
