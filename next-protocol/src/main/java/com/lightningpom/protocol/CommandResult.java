package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of a dispatched command, including any explicitly collected output chunks.
 *
 * <p>The trailing proof fields say under which rulebook and with which directory and environment the command
 * actually ran. They are nullable because an older agent does not send them, and they are additive because a
 * frame a peer only partly understands is decoded with the unknown fields dropped. The environment is
 * represented by its names and a digest of the values, never by the values themselves.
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
        boolean outputIncomplete,
        List<CommandOutput> outputs,
        Boolean outputTruncated,
        Boolean outputStreamIncomplete,
        String policyId,
        String cwdRootId,
        String cwdRelative,
        List<String> envNames,
        String envSha256,
        String refusalCode,
        String refusalField) {

    public static final OpaqueBytes EMPTY_SHA256 =
            OpaqueBytes.fromHex("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");

    public CommandResult {
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(stdoutSha256, "stdoutSha256");
        Objects.requireNonNull(stderrSha256, "stderrSha256");
        outputs = outputs == null ? List.of() : List.copyOf(outputs);
        outputTruncated = Boolean.TRUE.equals(outputTruncated);
        outputStreamIncomplete = Boolean.TRUE.equals(outputStreamIncomplete);
        envNames = envNames == null
                ? List.of()
                : envNames.stream().filter(Objects::nonNull).distinct().sorted().toList();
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
                false,
                null,
                null,
                null,
                List.of(),
                null,
                null,
                null);
    }

    /** The shape a control plane rebuilds when it overlays ordered output chunks on the agent's answer. */
    public CommandResult(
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
                outputs,
                outputTruncated,
                outputStreamIncomplete,
                null,
                null,
                null,
                List.of(),
                null,
                null,
                null);
    }
}
