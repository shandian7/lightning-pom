package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/** Outcome of a dispatched command, including any explicitly collected output chunks. */
public record CommandResult(
        String commandId,
        Integer exitCode,
        OpaqueBytes stdoutSha256,
        int stdoutBytes,
        OpaqueBytes stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean timedOut,
        boolean outputIncomplete,
        List<CommandOutput> outputs,
        Boolean outputTruncated,
        Boolean outputStreamIncomplete) {

    public static final OpaqueBytes EMPTY_SHA256 =
            OpaqueBytes.fromHex("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");

    public CommandResult {
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(stdoutSha256, "stdoutSha256");
        Objects.requireNonNull(stderrSha256, "stderrSha256");
        outputs = outputs == null ? List.of() : List.copyOf(outputs);
        outputTruncated = Boolean.TRUE.equals(outputTruncated);
        outputStreamIncomplete = Boolean.TRUE.equals(outputStreamIncomplete);
    }

    public CommandResult(
            String commandId,
            Integer exitCode,
            OpaqueBytes stdoutSha256,
            int stdoutBytes,
            OpaqueBytes stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean timedOut,
            boolean outputIncomplete) {
        this(
                commandId,
                exitCode,
                stdoutSha256,
                stdoutBytes,
                stderrSha256,
                stderrBytes,
                truncated,
                timedOut,
                outputIncomplete,
                List.of(),
                false,
                false);
    }
}
