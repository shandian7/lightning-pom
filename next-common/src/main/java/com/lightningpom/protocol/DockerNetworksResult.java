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

/** The networks the engine knows about. */
public record DockerNetworksResult(String requestId, List<Network> networks, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public DockerNetworksResult(String requestId, List<Network> networks) {
        this(requestId, networks, false);
    }

    public DockerNetworksResult {
        Objects.requireNonNull(requestId, "requestId");
        networks = List.copyOf(networks);
    }

    public record Network(String id, String name, String driver, String scope) {

        public Network {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(driver, "driver");
            Objects.requireNonNull(scope, "scope");
        }
    }
}
