package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Ends one container log stream.
 *
 * <p>This frame is an answer, not a request: the agent sends it once when the stream is over, and the control
 * plane stops waiting for chunks on that request id. An engine failure does not use this frame - it travels as
 * the existing {@link DockerFailure}, correlated by {@code requestId}, because "the engine broke" and "the log
 * stream ended" are different next steps for an operator.
 */
public record DockerLogClose(String requestId, DockerLogCloseReason reason) {

    public DockerLogClose {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(reason, "reason");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }
}
