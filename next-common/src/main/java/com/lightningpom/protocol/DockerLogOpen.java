package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Asks one agent to stream one container's logs.
 *
 * <p>{@code tail} is the snapshot: the engine answers with that many of the newest lines before it starts
 * following. The ceiling exists because this number becomes an engine query parameter and the control plane's
 * log drawer reads the newest lines, not a replayed archive; a caller that wants more asks again with a larger
 * tail only by changing this contract.
 *
 * <p>{@code follow} says whether the stream ends with the snapshot or stays open for lines written later. Both
 * modes close with a {@link DockerLogClose}: a snapshot has finished, a follow stream ended because the
 * container stopped or the control plane cancelled it.
 */
public record DockerLogOpen(String requestId, String containerId, int tail, boolean follow) {

    public static final int MIN_TAIL = 1;
    public static final int MAX_TAIL = 1_000;

    public DockerLogOpen {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(containerId, "containerId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        // The same shape the action frame applies: this value becomes an engine path segment, so whitespace,
        // slashes and a leading dash are refused before anything carries it.
        DockerActionRequest.requireContainerId(containerId);
        if (tail < MIN_TAIL || tail > MAX_TAIL) {
            throw new IllegalArgumentException(
                    "tail must be between " + MIN_TAIL + " and " + MAX_TAIL + ", got " + tail);
        }
    }
}
