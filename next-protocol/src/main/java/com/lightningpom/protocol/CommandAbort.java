package com.lightningpom.protocol;

/**
 * Control-plane initiated abort of an in-flight command. The agent acknowledges with a
 * {@link CommandResult} whose {@code exitCode} is null.
 */
public record CommandAbort(String commandId, String reason) {

    public CommandAbort {
        if (commandId == null || commandId.isBlank()) {
            throw new IllegalArgumentException("commandId is required");
        }
    }
}
