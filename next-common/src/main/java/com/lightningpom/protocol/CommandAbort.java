package com.lightningpom.protocol;

/**
 * Control-plane initiated abort of an in-flight command. The agent acknowledges with a
 * {@link CommandResult} whose {@code exitCode} is null.
 */
public record CommandAbort(
        String commandId,
        String reason,
        String runId,
        String stageRunId,
        int attempt,
        String ackToken,
        boolean ackRequired) {

    /** The pre-ACK wire shape; existing callers keep their original behaviour. */
    public CommandAbort(String commandId, String reason) {
        this(commandId, reason, commandId, commandId, 1, commandId, false);
    }

    public CommandAbort {
        if (commandId == null || commandId.isBlank()) {
            throw new IllegalArgumentException("commandId is required");
        }
        if (runId == null
                || stageRunId == null
                || ackToken == null
                || runId.isBlank()
                || stageRunId.isBlank()
                || ackToken.isBlank()) {
            throw new IllegalArgumentException("runId, stageRunId and ackToken are required");
        }
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be at least 1");
        }
        WireText.requireWellFormed(commandId, "commandId");
        WireText.requireWellFormed(runId, "runId");
        WireText.requireWellFormed(stageRunId, "stageRunId");
        WireText.requireWellFormed(ackToken, "ackToken");
    }
}
