package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/** The images stored on one machine. Tags are the engine's own strings, in its order. */
public record DockerImagesResult(String requestId, List<Image> images, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public DockerImagesResult(String requestId, List<Image> images) {
        this(requestId, images, false);
    }

    public DockerImagesResult {
        Objects.requireNonNull(requestId, "requestId");
        images = List.copyOf(images);
    }

    public record Image(String id, List<String> repoTags, long sizeBytes, long createdEpochSeconds) {

        public Image {
            Objects.requireNonNull(id, "id");
            repoTags = List.copyOf(repoTags);
        }
    }
}
