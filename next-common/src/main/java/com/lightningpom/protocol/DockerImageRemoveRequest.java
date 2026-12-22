package com.lightningpom.protocol;

import java.util.Objects;

/** Asks one machine to delete one image. Force is what removes an image containers still reference. */
public record DockerImageRemoveRequest(String requestId, String image, boolean force) {

    public DockerImageRemoveRequest {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        DockerImageRef.require(image);
    }
}
