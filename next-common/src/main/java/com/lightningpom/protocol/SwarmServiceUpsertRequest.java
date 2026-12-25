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

/**
 * Creates a new Swarm service or rewrites an existing one from its whole specification.
 *
 * <p>{@code serviceId} is null on create and the engine assigns the id. On update it names the service and
 * carries the engine {@code version} the spec was read at: the engine refuses the rewrite if somebody changed
 * the service meanwhile, which is the optimistic concurrency decision 5 requires for service updates. A create
 * has no version to compare, so the two shapes are kept apart here rather than by a nullable combination that
 * a sender could fill in twice.
 *
 * <p>The full spec travels as one record (decision 3), not a string: the agent validates every field group at
 * the edge and maps it to the engine's own model. Nothing about a service is inferred from its previous state
 * on the platform, because the platform keeps no copy of a service that could drift from the engine.
 */
public record SwarmServiceUpsertRequest(String requestId, String serviceId, Long version, SwarmServiceSpec spec) {

    public SwarmServiceUpsertRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(spec, "spec");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        if (serviceId == null) {
            if (version != null) {
                throw new IllegalArgumentException("a create carries no engine version");
            }
        } else {
            SwarmServiceActionRequest.requireServiceId(serviceId);
            if (version == null || version < 0) {
                throw new IllegalArgumentException("an update requires a non-negative engine version");
            }
        }
    }

    /** True when the engine is to create a service rather than rewrite one. */
    public boolean isCreate() {
        return serviceId == null;
    }
}
