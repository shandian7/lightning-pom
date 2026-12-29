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
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The arguments of a cluster-scoped Swarm action, all nullable so one record can serve five actions.
 *
 * <p>The action decides which fields may be present; {@link #validateFor(SwarmServiceAction)} refuses a frame
 * that carries a field belonging to another action, the same rule the service request applies. The record is
 * deliberately one flat shape rather than five classes: the wire has one frame, and a polymorphic body would
 * need a discriminator the engine does not have.
 *
 * <p>Every value is bounded here, before it becomes an engine argument: node and swarm ids are used as engine
 * path segments, addresses are host:port pairs, and the join token is the only credential in this group - it is
 * carried to the engine and never written to the chain.
 */
public record SwarmClusterActionArgs(
        String nodeId,
        String confirmNodeId,
        String confirmSwarmId,
        Boolean force,
        String listenAddr,
        String advertiseAddr,
        List<String> remoteAddrs,
        String joinToken,
        String availability,
        String role,
        Boolean confirmInit,
        Boolean confirmJoin) {

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}");
    private static final Pattern ADDRESS = Pattern.compile("[A-Za-z0-9.:\\[\\]-]{1,255}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._-]{1,4096}");
    private static final Set<String> AVAILABILITIES = Set.of("ACTIVE", "PAUSE", "DRAIN");
    private static final Set<String> ROLES = Set.of("WORKER", "MANAGER");
    private static final int MAX_REMOTE_ADDRS = 10;

    public SwarmClusterActionArgs {
        remoteAddrs = remoteAddrs == null ? null : List.copyOf(remoteAddrs);
    }

    /**
     * Checks the shape of one action's arguments. Called by the request record, so a frame that put an init
     * address on a node update fails before it travels.
     */
    public void validateFor(SwarmServiceAction action) {
        if (!action.isCluster()) {
            throw new IllegalArgumentException(action + " is not a cluster action");
        }
        switch (action) {
            case INIT -> validateInit();
            case JOIN -> validateJoin();
            case LEAVE -> validateLeave();
            case REMOVE_NODE -> validateRemoveNode();
            case UPDATE_NODE -> validateUpdateNode();
            default -> throw new IllegalArgumentException(action + " is not a cluster action");
        }
    }

    private void validateInit() {
        if (!Boolean.TRUE.equals(confirmInit)) {
            throw new IllegalArgumentException("initialising a swarm requires confirmInit=true");
        }
        requireNull(nodeId, "nodeId");
        requireNull(confirmNodeId, "confirmNodeId");
        requireNull(confirmSwarmId, "confirmSwarmId");
        requireNull(remoteAddrs, "remoteAddrs");
        requireNull(joinToken, "joinToken");
        requireNull(availability, "availability");
        requireNull(role, "role");
        requireNull(confirmJoin, "confirmJoin");
        requireAddressOrNull(listenAddr, "listenAddr");
        requireAddressOrNull(advertiseAddr, "advertiseAddr");
    }

    private void validateJoin() {
        if (!Boolean.TRUE.equals(confirmJoin)) {
            throw new IllegalArgumentException("joining a swarm requires confirmJoin=true");
        }
        requireRemoteAddrs();
        requireJoinToken();
        requireNull(nodeId, "nodeId");
        requireNull(confirmNodeId, "confirmNodeId");
        requireNull(confirmSwarmId, "confirmSwarmId");
        requireNull(availability, "availability");
        requireNull(role, "role");
        requireNull(confirmInit, "confirmInit");
        requireAddressOrNull(listenAddr, "listenAddr");
        requireAddressOrNull(advertiseAddr, "advertiseAddr");
    }

    private void requireRemoteAddrs() {
        if (remoteAddrs == null || remoteAddrs.isEmpty()) {
            throw new IllegalArgumentException("joining a swarm requires at least one remote address");
        }
        if (remoteAddrs.size() > MAX_REMOTE_ADDRS) {
            throw new IllegalArgumentException("at most " + MAX_REMOTE_ADDRS + " remote addresses are allowed");
        }
        for (String remote : remoteAddrs) {
            if (remote == null || !ADDRESS.matcher(remote).matches()) {
                throw new IllegalArgumentException("remote address is not a host:port pair: " + remote);
            }
        }
    }

    private void requireJoinToken() {
        if (joinToken == null || !TOKEN.matcher(joinToken).matches()) {
            throw new IllegalArgumentException("a join token is required and bounded");
        }
    }

    private void validateLeave() {
        if (confirmSwarmId == null || !ID.matcher(confirmSwarmId).matches()) {
            throw new IllegalArgumentException("leaving a swarm requires the engine's swarm id as confirmSwarmId");
        }
        if (force == null) {
            throw new IllegalArgumentException("leaving a swarm requires an explicit force flag");
        }
        requireNull(nodeId, "nodeId");
        requireNull(confirmNodeId, "confirmNodeId");
        requireNull(listenAddr, "listenAddr");
        requireNull(advertiseAddr, "advertiseAddr");
        requireNull(remoteAddrs, "remoteAddrs");
        requireNull(joinToken, "joinToken");
        requireNull(availability, "availability");
        requireNull(role, "role");
        requireNull(confirmInit, "confirmInit");
        requireNull(confirmJoin, "confirmJoin");
    }

    private void validateRemoveNode() {
        requireNode(nodeId);
        if (!nodeId.equals(confirmNodeId)) {
            throw new IllegalArgumentException("confirmNodeId must equal the node being removed");
        }
        requireNull(confirmSwarmId, "confirmSwarmId");
        requireNull(force, "force");
        requireNull(listenAddr, "listenAddr");
        requireNull(advertiseAddr, "advertiseAddr");
        requireNull(remoteAddrs, "remoteAddrs");
        requireNull(joinToken, "joinToken");
        requireNull(availability, "availability");
        requireNull(role, "role");
        requireNull(confirmInit, "confirmInit");
        requireNull(confirmJoin, "confirmJoin");
    }

    private void validateUpdateNode() {
        requireNode(nodeId);
        if (availability == null && role == null) {
            throw new IllegalArgumentException("a node update names availability, role, or both");
        }
        if (availability != null && !AVAILABILITIES.contains(availability)) {
            throw new IllegalArgumentException("availability must be ACTIVE, PAUSE or DRAIN");
        }
        if (role != null && !ROLES.contains(role)) {
            throw new IllegalArgumentException("role must be WORKER or MANAGER");
        }
        requireNull(confirmNodeId, "confirmNodeId");
        requireNull(confirmSwarmId, "confirmSwarmId");
        requireNull(force, "force");
        requireNull(listenAddr, "listenAddr");
        requireNull(advertiseAddr, "advertiseAddr");
        requireNull(remoteAddrs, "remoteAddrs");
        requireNull(joinToken, "joinToken");
        requireNull(confirmInit, "confirmInit");
        requireNull(confirmJoin, "confirmJoin");
    }

    /** The shape {@code INIT} carries; every other group is empty. */
    public static SwarmClusterActionArgs init(
            String listenAddr, String advertiseAddr, Boolean force, Boolean confirmInit) {
        return new SwarmClusterActionArgs(
                null, null, null, force, listenAddr, advertiseAddr, null, null, null, null, confirmInit, null);
    }

    /** The shape {@code JOIN} carries; every other group is empty. The token travels, never the chain. */
    public static SwarmClusterActionArgs join(
            List<String> remoteAddrs, String joinToken, String listenAddr, String advertiseAddr, Boolean confirmJoin) {
        return new SwarmClusterActionArgs(
                null,
                null,
                null,
                null,
                listenAddr,
                advertiseAddr,
                remoteAddrs,
                joinToken,
                null,
                null,
                null,
                confirmJoin);
    }

    /** The shape {@code LEAVE} carries; every other group is empty. */
    public static SwarmClusterActionArgs leave(String confirmSwarmId, Boolean force) {
        return new SwarmClusterActionArgs(
                null, null, confirmSwarmId, force, null, null, null, null, null, null, null, null);
    }

    /** The shape {@code REMOVE_NODE} carries; every other group is empty. */
    public static SwarmClusterActionArgs removeNode(String nodeId, String confirmNodeId) {
        return new SwarmClusterActionArgs(
                nodeId, confirmNodeId, null, null, null, null, null, null, null, null, null, null);
    }

    /** The shape {@code UPDATE_NODE} carries; every other group is empty. */
    public static SwarmClusterActionArgs updateNode(String nodeId, String availability, String role) {
        return new SwarmClusterActionArgs(
                nodeId, null, null, null, null, null, null, null, availability, role, null, null);
    }

    /** The node id both ends validate before it becomes an engine argument. */
    public static String requireNodeId(String nodeId) {
        if (nodeId == null || !ID.matcher(nodeId).matches()) {
            throw new IllegalArgumentException("nodeId is not a Swarm node id: " + nodeId);
        }
        return nodeId;
    }

    private static void requireNode(String nodeId) {
        if (nodeId == null || !ID.matcher(nodeId).matches()) {
            throw new IllegalArgumentException("nodeId is not a Swarm node id: " + nodeId);
        }
    }

    private static void requireNull(Object value, String field) {
        if (value != null) {
            throw new IllegalArgumentException("a " + field + " does not belong to this action");
        }
    }

    private static void requireAddressOrNull(String value, String field) {
        if (value != null && !ADDRESS.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " is not a host:port pair");
        }
    }
}
