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
 * Asks the agent for one Swarm list.
 *
 * <p>{@code requestId} is the control plane's correlation handle, not a Swarm id: several actors may read the
 * same machine at once and the answers have to land on the right waiter.
 *
 * <p>The request asks a question only the engine can answer. Whether this machine is a Swarm manager is not
 * carried here - the engine decides that, and the answer is either the list or a failure saying why there is
 * none.
 */
public record SwarmListRequest(String requestId, SwarmResource resource) {

    public SwarmListRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(resource, "resource");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }
}
