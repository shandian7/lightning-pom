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

/**
 * One machine's containers, as the engine described them.
 *
 * <p>The fields are the ones an operator acts on. Environment variables, mounts and the raw inspect
 * document are deliberately absent: a listing that carries them would make a read face the easiest way
 * to pull secrets off a machine, and the container reads never need them.
 */
public record DockerContainersResult(String requestId, List<Container> containers, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public DockerContainersResult(String requestId, List<Container> containers) {
        this(requestId, containers, false);
    }

    public DockerContainersResult {
        Objects.requireNonNull(requestId, "requestId");
        containers = List.copyOf(containers);
    }

    /** One row. {@code name} is the engine's first name without the leading slash. */
    public record Container(String id, String name, String image, String state, String status) {

        public Container {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(image, "image");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(status, "status");
        }
    }
}
