package com.lightningpom.protocol;

import java.util.Objects;

/** What a completed image removal names back: the reference it was asked for. */
public record DockerImageRemoveResult(String requestId, String image) {

    public DockerImageRemoveResult {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        DockerImageRef.require(image);
    }
}
