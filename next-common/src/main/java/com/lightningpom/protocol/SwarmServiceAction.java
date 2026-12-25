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

/**
 * The cluster-scoped actions on the Swarm action frame (the Swarm API contract).
 *
 * <p>They live on the same frame as the service actions because they are the same kind of fact - one engine
 * command, accepted or refused - and the enum is append-only: the service values were shipped first and the
 * cluster values were added without renumbering them. What differs is the target: a service action names a
 * service, a cluster action names the machine's own swarm or one of its nodes, so the request record carries a
 * separate, nullable argument group for them.
 */
public enum SwarmServiceAction {
    /** Remove one service. Carries the operator's echo of the service name and no other argument. */
    REMOVE,
    /** Replace the image one service runs. Carries the new image and the engine version it was read at. */
    IMAGE_UPDATE,
    /** Turn this machine into a manager of a new single-node cluster. Carries an explicit confirmation. */
    INIT,
    /** Join this machine to an existing cluster with a join token. Carries an explicit confirmation. */
    JOIN,
    /** Make this machine leave its cluster. Carries the cluster-id echo and an explicit force flag. */
    LEAVE,
    /** Remove one node from the cluster. Carries the node-id echo. */
    REMOVE_NODE,
    /** Change one node's availability or role. Carries no echo, but at least one of the two fields. */
    UPDATE_NODE;

    /** Whether this action is about the cluster and its nodes rather than one service. */
    public boolean isCluster() {
        return this == INIT || this == JOIN || this == LEAVE || this == REMOVE_NODE || this == UPDATE_NODE;
    }
}
