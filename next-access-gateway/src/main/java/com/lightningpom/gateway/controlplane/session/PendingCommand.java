package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/** One command dispatch parked on its answer and its ordered output prefix. */
final class PendingCommand {

    static final long MAX_OUTPUT_BYTES = 50L * 1024 * 1024;

    final CompletableFuture<CommandResult> answer;
    final AtomicInteger idleReports = new AtomicInteger();
    private final List<CommandOutput> outputs = new ArrayList<>();
    private long outputBytes;
    private long lastOutputSeq;
    private boolean outputTruncated;
    private boolean outputStreamIncomplete;

    PendingCommand(CompletableFuture<CommandResult> answer) {
        this.answer = answer;
    }

    synchronized void output(CommandOutput output) {
        if (output.seq() <= lastOutputSeq) {
            return;
        }
        if (output.seq() != lastOutputSeq + 1) {
            outputStreamIncomplete = true;
        }
        lastOutputSeq = output.seq();
        int bytes = output.text().getBytes(StandardCharsets.UTF_8).length;
        if (outputBytes + bytes > MAX_OUTPUT_BYTES) {
            outputTruncated = true;
            return;
        }
        outputs.add(output);
        outputBytes += bytes;
        outputTruncated |= output.truncated();
    }

    synchronized CommandResult result(CommandResult result) {
        return new CommandResult(
                result.commandId(),
                result.exitCode(),
                result.stdoutSha256(),
                result.stdoutBytes(),
                result.stderrSha256(),
                result.stderrBytes(),
                result.truncated(),
                result.timedOut(),
                result.outputIncomplete() || outputStreamIncomplete,
                List.copyOf(outputs),
                result.outputTruncated() || outputTruncated,
                result.outputStreamIncomplete() || outputStreamIncomplete,
                result.policyId(),
                result.cwdRootId(),
                result.cwdRelative(),
                result.envNames(),
                result.envSha256(),
                result.refusalCode(),
                result.refusalField());
    }
}
