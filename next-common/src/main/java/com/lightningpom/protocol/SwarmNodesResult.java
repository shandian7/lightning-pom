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
 * One machine's Swarm nodes, as the engine described them.
 *
 * <p>The fields are the ones an operator acts on: which node is the manager, which one is down, which one is
 * being drained. The node's own labels, its engine version and its resources are deliberately absent - a
 * listing that carried them would make a read face the easiest way to pull a cluster's configuration off a
 * machine.
 */
public record SwarmNodesResult(String requestId, List<Node> nodes, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public SwarmNodesResult(String requestId, List<Node> nodes) {
        this(requestId, nodes, false);
    }

    public SwarmNodesResult {
        Objects.requireNonNull(requestId, "requestId");
        nodes = List.copyOf(nodes);
    }

    /**
     * One row.
     *
     * @param name the name the cluster knows the node by, which is the label an operator reads
     * @param state the engine's own state for the node ({@code READY}, {@code DOWN}, {@code DISCONNECTED}, ...)
     * @param role {@code MANAGER} or {@code WORKER}; who leads the cluster, not who owns it
     * @param availability {@code ACTIVE}, {@code PAUSE} or {@code DRAIN}; what the scheduler may do with it
     */
    public record Node(String id, String name, String address, String state, String role, String availability) {

        public Node {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(address, "address");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(availability, "availability");
        }
    }
}
