package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Ends one exec session early: the control plane closed its terminal or no longer waits for the process.
 *
 * <p>The agent closes the engine stream and best-effort stops the process, then sends {@link DockerExecExit}
 * with whatever code the engine can still report. Cancelling a session that already ended is not an error.
 */
public record DockerExecCancel(String requestId) {

    public DockerExecCancel {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
    }
}
