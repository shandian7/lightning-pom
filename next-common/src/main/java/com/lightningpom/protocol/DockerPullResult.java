package com.lightningpom.protocol;

import java.util.Objects;

/** What a completed pull names back: the reference it was asked for. */
public record DockerPullResult(String requestId, String image) {

    public DockerPullResult {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        DockerImageRef.require(image);
    }
}
