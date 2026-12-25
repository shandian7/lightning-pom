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
 * Asks the manager to change one service, or this machine's cluster and its nodes.
 *
 * <p>One frame carries both because both are one bounded action against the engine and the result shape is
 * the same. The action decides which half of the record is present: a service action names a
 * {@link #serviceId} and carries its own echo/image/version, a cluster action leaves that half empty and
 * carries a {@link #cluster} group. A frame that mixed the two halves would be a second intent hidden inside
 * the first, so each action refuses the other half's fields.
 *
 * <p>{@link #REMOVE} carries the operator's echo of the service name - {@code confirmName} - because deleting
 * a service is the destructive action decision 5 of the public API contract put behind a server-side check;
 * the comparison belongs on the agent, next to the engine that owns the name. The cluster actions carry their
 * own confirmations there: {@code confirmInit}, {@code confirmJoin}, {@code confirmSwarmId},
 * {@code confirmNodeId}, and an explicit {@code force} for {@code LEAVE}.
 *
 * <p>All fields are bounded here, before they travel. An id becomes an engine argument, the image is handed to
 * the engine client, and the version is a non-negative count.
 */
public record SwarmServiceActionRequest(
        String requestId,
        SwarmServiceAction action,
        String serviceId,
        String confirmName,
        String image,
        Long version,
        SwarmClusterActionArgs cluster) {

    private static final Pattern SERVICE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}");
    private static final int MAX_CONFIRM_CHARS = 128;

    /** The shape the first service actions shipped with: no cluster group. */
    public SwarmServiceActionRequest(
            String requestId,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            Long version) {
        this(requestId, action, serviceId, confirmName, image, version, null);
    }

    public SwarmServiceActionRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(action, "action");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        if (action.isCluster()) {
            requireNull(serviceId, "serviceId");
            requireNull(confirmName, "confirmName");
            requireNull(image, "image");
            requireNull(version, "version");
            if (cluster == null) {
                throw new IllegalArgumentException(action + " requires its cluster arguments");
            }
            cluster.validateFor(action);
        } else {
            requireNull(cluster, "cluster");
            Objects.requireNonNull(serviceId, "serviceId");
            requireServiceId(serviceId);
            switch (action) {
                case REMOVE -> {
                    if (confirmName == null || confirmName.isBlank()) {
                        throw new IllegalArgumentException("removing a service requires confirmName");
                    }
                    if (confirmName.length() > MAX_CONFIRM_CHARS) {
                        throw new IllegalArgumentException(
                                "confirmName is at most " + MAX_CONFIRM_CHARS + " characters");
                    }
                    if (image != null || version != null) {
                        throw new IllegalArgumentException("a removal carries neither an image nor a version");
                    }
                }
                case IMAGE_UPDATE -> {
                    DockerImageRef.require(image);
                    if (version == null || version < 0) {
                        throw new IllegalArgumentException("an image update requires a non-negative engine version");
                    }
                    if (confirmName != null) {
                        throw new IllegalArgumentException("an image update needs no confirmation name");
                    }
                }
                default -> throw new IllegalArgumentException(action + " is not a service action");
            }
        }
    }

    /** The one bound both ends apply before the id travels or becomes an engine argument. */
    public static String requireServiceId(String serviceId) {
        if (serviceId == null || !SERVICE_ID.matcher(serviceId).matches()) {
            throw new IllegalArgumentException("serviceId is not a Swarm service id: " + serviceId);
        }
        return serviceId;
    }

    private static void requireNull(Object value, String field) {
        if (value != null) {
            throw new IllegalArgumentException("a " + field + " does not belong to this action");
        }
    }
}
