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

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Asks one machine to move one container to a new state.
 *
 * <p>The container id is bounded here, before it can travel: it becomes a path segment in the control
 * plane's URL and a value handed to the engine's client. The shape admits ids, names and short ids, never
 * whitespace, slashes or a leading dash.
 */
public record DockerActionRequest(String requestId, DockerContainerAction action, String containerId, boolean force) {

    private static final Pattern CONTAINER_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}");

    public DockerActionRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(containerId, "containerId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        requireContainerId(containerId);
        if (force && action != DockerContainerAction.REMOVE) {
            throw new IllegalArgumentException("force is only meaningful when removing a container");
        }
    }

    /** The one bound both ends apply before the id becomes a path segment or an engine argument. */
    public static String requireContainerId(String containerId) {
        if (containerId == null || !CONTAINER_ID.matcher(containerId).matches()) {
            throw new IllegalArgumentException("containerId is not a container id or name: " + containerId);
        }
        return containerId;
    }
}
