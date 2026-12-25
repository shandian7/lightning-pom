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
package com.lightningpom.core.port;

import java.util.List;
import java.util.Objects;

/**
 * One listing and whether the machine stopped before it ran out of room.
 *
 * <p>The agent caps a list at a frame the session can carry; the cap is invisible unless it is reported, and an
 * operator who sees 500 of 1,500 containers with no note would reasonably conclude the machine runs 500. The flag
 * travels beside the rows rather than inside them because it describes the answer, not any container.
 */
public record DockerListing<T>(List<T> items, boolean truncated) {

    public DockerListing {
        Objects.requireNonNull(items, "items");
        items = List.copyOf(items);
    }

    /** An answer that was not cut. */
    public static <T> DockerListing<T> complete(List<T> items) {
        return new DockerListing<>(items, false);
    }
}
