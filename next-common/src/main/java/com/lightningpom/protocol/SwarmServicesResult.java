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
 * One machine's Swarm services, as the engine described them.
 *
 * <p>The row is what an operator reads to know what a service is and how many copies it should have. The
 * service's whole specification is not here: it is the engine's, and it is read when a service is changed
 * rather than listed.
 */
public record SwarmServicesResult(String requestId, List<Service> services, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public SwarmServicesResult(String requestId, List<Service> services) {
        this(requestId, services, false);
    }

    public SwarmServicesResult {
        Objects.requireNonNull(requestId, "requestId");
        services = List.copyOf(services);
    }

    /**
     * One row.
     *
     * @param mode {@code REPLICATED} or {@code GLOBAL}; how many copies the cluster runs
     * @param replicas the number of copies a replicated service asks for
     * @param spec the whole specification the console edits, or null when the agent predates this field
     * @param version the engine version the spec was read at, or null when the agent predates this field
     */
    public record Service(
            String id, String name, String image, String mode, int replicas, SwarmServiceSpec spec, Long version) {

        /** The shape the read face shipped with: the list summary and no spec readback. */
        public Service(String id, String name, String image, String mode, int replicas) {
            this(id, name, image, mode, replicas, null, null);
        }

        public Service {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(image, "image");
            Objects.requireNonNull(mode, "mode");
        }
    }
}
