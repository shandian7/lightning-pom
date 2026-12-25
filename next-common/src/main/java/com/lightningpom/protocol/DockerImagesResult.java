/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
