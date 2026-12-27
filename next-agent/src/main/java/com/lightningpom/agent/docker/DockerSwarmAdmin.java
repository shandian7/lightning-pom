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
package com.lightningpom.agent.docker;

import com.github.dockerjava.api.exception.BadRequestException;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotAcceptableException;
import com.github.dockerjava.api.model.SwarmNode;
import com.github.dockerjava.api.model.SwarmNodeAvailability;
import com.github.dockerjava.api.model.SwarmNodeRole;
import com.github.dockerjava.api.model.SwarmNodeSpec;
import com.github.dockerjava.api.model.SwarmSpec;
import com.lightningpom.core.port.DockerSwarmException;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * The Swarm half of the local engine: the cluster's own listings and the changes that need its two facts - the
 * service's name and version, the swarm's id and node list. A question the engine understood and refused travels
 * as a classified {@link DockerSwarmException}; a dead socket becomes "this machine cannot answer".
 */
final class DockerSwarmAdmin {

    private DockerSwarmAdmin() {}

    /**
     * The cluster's nodes, as the manager's engine describes them.
     *
     * <p>A machine that is not a manager is refused by the engine itself, and that refusal is the answer: the
     * platform keeps no copy of the cluster and cannot know before asking.
     */
    static List<SwarmNodesResult.Node> nodes(DockerClientPool clients) {
        return readingSwarm(
                "nodes",
                () -> clients.listing().listSwarmNodesCmd().exec().stream()
                        .map(node -> new SwarmNodesResult.Node(
                                DockerListings.text(node.getId()),
                                DockerListings.text(
                                        node.getSpec() == null
                                                ? null
                                                : node.getSpec().getName()),
                                DockerListings.text(
                                        node.getStatus() == null
                                                ? null
                                                : node.getStatus().getAddress()),
                                name(
                                        node.getStatus() == null
                                                ? null
                                                : node.getStatus().getState()),
                                name(
                                        node.getSpec() == null
                                                ? null
                                                : node.getSpec().getRole()),
                                name(
                                        node.getSpec() == null
                                                ? null
                                                : node.getSpec().getAvailability())))
                        .toList());
    }

    /** The services the cluster runs, as the manager's engine describes them. */
    static List<SwarmServicesResult.Service> services(DockerClientPool clients) {
        return readingSwarm(
                "services",
                () -> clients.listing().listServicesCmd().exec().stream()
                        .map(service -> {
                            var spec = service.getSpec();
                            return new SwarmServicesResult.Service(
                                    DockerListings.text(service.getId()),
                                    DockerListings.text(spec == null ? null : spec.getName()),
                                    DockerListings.text(SwarmSpecMapping.image(spec)),
                                    name(SwarmSpecMapping.mode(spec)),
                                    SwarmSpecMapping.replicas(spec),
                                    spec == null ? null : SwarmSpecMapping.toWireSpec(spec),
                                    service.getVersion() == null
                                            ? null
                                            : service.getVersion().getIndex());
                        })
                        .toList());
    }

    /** The tasks the cluster is running right now, as the manager's engine describes them. */
    static List<SwarmTasksResult.Task> tasks(DockerClientPool clients) {
        return readingSwarm(
                "tasks",
                () -> clients.listing().listTasksCmd().exec().stream()
                        .map(task -> new SwarmTasksResult.Task(
                                DockerListings.text(task.getId()),
                                DockerListings.text(task.getName()),
                                DockerListings.text(task.getServiceId()),
                                DockerListings.text(task.getNodeId()),
                                name(task.getDesiredState()),
                                task.getStatus() == null
                                        ? ""
                                        : name(task.getStatus().getState())))
                        .toList());
    }

    /**
     * Changes one service after checking the two facts only the engine owns: the service's name (the removal
     * echo) and its current version (the update's optimistic token). A caller that guessed either gets a
     * refusal here, before the engine is asked to change anything.
     */
    static void changeService(
            DockerClientPool clients,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            long version) {
        changingSwarm(action.name().toLowerCase(Locale.ROOT) + " " + serviceId, () -> {
            var service = clients.listing().inspectServiceCmd(serviceId).exec();
            switch (action) {
                case REMOVE -> {
                    String actual = service.getSpec() == null
                            ? ""
                            : DockerListings.text(service.getSpec().getName());
                    if (!actual.equals(confirmName)) {
                        throw new DockerSwarmException(
                                DockerSwarmException.Reason.REJECTED, "confirmName does not name this service");
                    }
                    clients.listing().removeServiceCmd(serviceId).exec();
                }
                case IMAGE_UPDATE -> {
                    long current =
                            service.getVersion() == null || service.getVersion().getIndex() == null
                                    ? -1
                                    : service.getVersion().getIndex();
                    if (current != version) {
                        throw new DockerSwarmException(
                                DockerSwarmException.Reason.REJECTED,
                                "the service changed while the update was in flight");
                    }
                    var spec = service.getSpec();
                    if (spec == null
                            || spec.getTaskTemplate() == null
                            || spec.getTaskTemplate().getContainerSpec() == null) {
                        throw new DockerSwarmException(
                                DockerSwarmException.Reason.REJECTED, "the service has no image to replace");
                    }
                    var container = spec.getTaskTemplate().getContainerSpec().withImage(image);
                    var changed = spec.withTaskTemplate(spec.getTaskTemplate().withContainerSpec(container));
                    clients.listing()
                            .updateServiceCmd(serviceId, changed)
                            .withVersion(version)
                            .exec();
                }
            }
        });
    }

    /** Creates a service from the whole spec, or rewrites one at the version it was read at. */
    static String upsertService(DockerClientPool clients, SwarmServiceSpec spec, String serviceId, long version) {
        return changingSwarmReturning("upsert " + spec.name(), () -> {
            var engineSpec = SwarmSpecMapping.toEngineSpec(spec);
            if (serviceId == null) {
                var response = clients.listing().createServiceCmd(engineSpec).exec();
                return DockerListings.text(response.getId());
            }
            clients.listing()
                    .updateServiceCmd(serviceId, engineSpec)
                    .withVersion(version)
                    .exec();
            return serviceId;
        });
    }

    /**
     * Runs one cluster-scoped action against the engine. The two echoes that only the engine can confirm are
     * checked here, next to it: {@code LEAVE} against the swarm's current id, {@code REMOVE_NODE} against the
     * node list. A mismatch is a refusal, not a discarded request.
     */
    static void changeCluster(DockerClientPool clients, SwarmServiceAction action, SwarmClusterActionArgs args) {
        changingSwarm("change the swarm " + action, () -> {
            switch (action) {
                case INIT ->
                    clients.listing()
                            .initializeSwarmCmd(new SwarmSpec())
                            .withListenAddr(args.listenAddr())
                            .withAdvertiseAddr(args.advertiseAddr())
                            .withForceNewCluster(Boolean.TRUE.equals(args.force()))
                            .exec();
                case JOIN ->
                    clients.listing()
                            .joinSwarmCmd()
                            .withRemoteAddrs(args.remoteAddrs())
                            .withJoinToken(args.joinToken())
                            .withListenAddr(args.listenAddr())
                            .withAdvertiseAddr(args.advertiseAddr())
                            .exec();
                case LEAVE -> {
                    String current = DockerListings.text(
                            clients.listing().inspectSwarmCmd().exec().getId());
                    if (!current.equals(args.confirmSwarmId())) {
                        throw new DockerSwarmException(
                                DockerSwarmException.Reason.REJECTED, "confirmSwarmId does not name this cluster");
                    }
                    clients.listing()
                            .leaveSwarmCmd()
                            .withForceEnabled(args.force())
                            .exec();
                }
                case REMOVE_NODE -> {
                    node(clients, args.nodeId());
                    clients.listing().removeSwarmNodeCmd(args.nodeId()).exec();
                }
                case UPDATE_NODE -> {
                    var node = node(clients, args.nodeId());
                    var spec = new SwarmNodeSpec()
                            .withAvailability(
                                    args.availability() == null
                                            ? null
                                            : SwarmNodeAvailability.valueOf(args.availability()))
                            .withRole(args.role() == null ? null : SwarmNodeRole.valueOf(args.role()));
                    clients.listing()
                            .updateSwarmNodeCmd()
                            .withSwarmNodeId(args.nodeId())
                            .withSwarmNodeSpec(spec)
                            .withVersion(
                                    node.getVersion() == null
                                            ? null
                                            : node.getVersion().getIndex())
                            .exec();
                }
                default ->
                    throw new DockerSwarmException(
                            DockerSwarmException.Reason.REJECTED, action + " is not a cluster action");
            }
        });
    }

    /** The node row the update/removal needs, or the engine's refusal that no such node is in this cluster. */
    static SwarmNode node(DockerClientPool clients, String nodeId) {
        return clients.listing().listSwarmNodesCmd().exec().stream()
                .filter(candidate -> nodeId.equals(candidate.getId()))
                .findFirst()
                .orElseThrow(() -> new DockerSwarmException(
                        DockerSwarmException.Reason.REJECTED, "no node " + nodeId + " in this cluster"));
    }

    /** The engine's own name for an enum value; empty rather than null when the engine left it out. */
    private static String name(Enum<?> value) {
        return value == null ? "" : value.name();
    }

    /**
     * Runs one Swarm listing and turns every way it can fail into the one answer the caller knows how to use.
     *
     * <p>The engine decides whether this machine can answer: a machine that is not a Swarm manager is refused
     * by the engine itself, and a machine whose socket is dead is refused by nobody. Both are "this machine
     * cannot answer", while a question the engine understood and refused is a different fact with a different
     * next step - which is why the two are different reasons.
     */
    static <T> T readingSwarm(String resource, Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            throw new DockerSwarmException(
                    swarmReason(e), "the local docker engine did not answer while listing the swarm " + resource);
        }
    }

    /**
     * Runs one Swarm change. A refusal raised here - a confirm name that did not match, a stale version - is
     * already classified and travels unchanged; only a failure that came from the engine socket is mapped.
     */
    static void changingSwarm(String what, Runnable call) {
        changingSwarmReturning(what, () -> {
            call.run();
            return null;
        });
    }

    /** The value-carrying sibling of {@link #changingSwarm}: same classification, one answer to return. */
    static <T> T changingSwarmReturning(String what, Supplier<T> call) {
        try {
            return call.get();
        } catch (DockerSwarmException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DockerSwarmException(swarmReason(e), "the local docker engine did not answer while " + what);
        }
    }

    /** The engine's own refusals are the engine's; anything else is this machine not answering. */
    private static DockerSwarmException.Reason swarmReason(RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof BadRequestException
                    || cause instanceof NotAcceptableException
                    || cause instanceof ConflictException) {
                return DockerSwarmException.Reason.REJECTED;
            }
        }
        return DockerSwarmException.Reason.UNAVAILABLE;
    }
}
