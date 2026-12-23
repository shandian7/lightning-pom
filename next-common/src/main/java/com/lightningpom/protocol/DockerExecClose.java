package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Closes an exec process's stdin, which is what a terminal sends at end of input.
 *
 * <p>It does not stop the process: a program that reads until EOF and then prints its answer needs the close
 * to be exactly that. Ending the process early is {@link DockerExecCancel}.
 */
public record DockerExecClose(String requestId) {

    public DockerExecClose {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
    }
}
