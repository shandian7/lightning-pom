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

import com.github.dockerjava.api.model.ContainerSpec;
import com.github.dockerjava.api.model.EndpointResolutionMode;
import com.github.dockerjava.api.model.EndpointSpec;
import com.github.dockerjava.api.model.Mount;
import com.github.dockerjava.api.model.MountType;
import com.github.dockerjava.api.model.PortConfig;
import com.github.dockerjava.api.model.PortConfig.PublishMode;
import com.github.dockerjava.api.model.PortConfigProtocol;
import com.github.dockerjava.api.model.ResourceRequirements;
import com.github.dockerjava.api.model.ResourceSpecs;
import com.github.dockerjava.api.model.ServiceGlobalModeOptions;
import com.github.dockerjava.api.model.ServiceModeConfig;
import com.github.dockerjava.api.model.ServiceReplicatedModeOptions;
import com.github.dockerjava.api.model.ServiceSpec;
import com.github.dockerjava.api.model.TaskSpec;
import com.github.dockerjava.api.model.UpdateConfig;
import com.github.dockerjava.api.model.UpdateFailureAction;
import com.github.dockerjava.api.model.UpdateOrder;
import com.lightningpom.protocol.SwarmServiceSpec;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The bounded wire spec and the engine's own model, translated in both directions.
 *
 * <p>Every vocabulary enum has the same name on both sides (the wire refuses anything else), so the mapping is
 * name-for-name. It is pure: no client, no socket, no state - which is why it can be read and tested apart from
 * the daemon that owns the connection.
 */
final class SwarmSpecMapping {

    private SwarmSpecMapping() {}

    /**
     * Maps the whole bounded spec into the engine's own model. Every vocabulary enum has the same name on both
     * sides (the wire refuses anything else), so the mapping is a name-for-name translation; a field group that
     * carries no values is left off the engine spec so the engine keeps its own default.
     */
    static ServiceSpec toEngineSpec(SwarmServiceSpec spec) {
        var mode = switch (spec.mode()) {
            case REPLICATED ->
                new ServiceModeConfig()
                        .withReplicated(new ServiceReplicatedModeOptions().withReplicas(spec.replicas()));
            case GLOBAL -> new ServiceModeConfig().withGlobal(new ServiceGlobalModeOptions());
        };

        var container = new ContainerSpec()
                .withImage(spec.image())
                .withArgs(spec.args().isEmpty() ? null : spec.args())
                .withCommand(spec.command().isEmpty() ? null : spec.command())
                .withEnv(spec.env().isEmpty() ? null : spec.env())
                .withHostname(spec.hostname());
        if (!spec.volumes().isEmpty()) {
            container.withMounts(spec.volumes().stream()
                    .map(volume -> new Mount()
                            .withType(MountType.valueOf(volume.type().name()))
                            .withSource(volume.source())
                            .withTarget(volume.target())
                            .withReadOnly(volume.readOnly()))
                    .toList());
        }
        var task = new TaskSpec().withContainerSpec(container);
        if (spec.resources() != null) {
            task.withResources(toEngineResources(spec.resources()));
        }

        var service = new ServiceSpec().withName(spec.name()).withMode(mode).withTaskTemplate(task);
        if (spec.endpoint() != null) {
            service.withEndpointSpec(toEngineEndpoint(spec.endpoint()));
        }
        if (spec.update() != null) {
            service.withUpdateConfig(toEnginePolicy(spec.update()));
        }
        if (spec.rollback() != null) {
            service.withRollbackConfig(toEnginePolicy(spec.rollback()));
        }
        return service;
    }

    private static ResourceRequirements toEngineResources(SwarmServiceSpec.Resources resources) {
        var requirements = new ResourceRequirements();
        if (resources.limits() != null) {
            requirements.withLimits(new ResourceSpecs()
                    .withNanoCPUs(resources.limits().nanoCpus())
                    .withMemoryBytes(resources.limits().memoryBytes()));
        }
        if (resources.reservations() != null) {
            requirements.withReservations(new ResourceSpecs()
                    .withNanoCPUs(resources.reservations().nanoCpus())
                    .withMemoryBytes(resources.reservations().memoryBytes()));
        }
        return requirements;
    }

    private static EndpointSpec toEngineEndpoint(SwarmServiceSpec.Endpoint endpoint) {
        var spec = new EndpointSpec()
                .withMode(
                        EndpointResolutionMode.valueOf(endpoint.resolutionMode().name()));
        if (!endpoint.ports().isEmpty()) {
            spec.withPorts(endpoint.ports().stream()
                    .map(port -> new PortConfig()
                            .withTargetPort(port.targetPort())
                            .withPublishedPort(port.publishedPort())
                            .withProtocol(
                                    PortConfigProtocol.valueOf(port.protocol().name()))
                            .withPublishMode(PublishMode.valueOf(
                                    port.publishMode().name().toLowerCase(Locale.ROOT))))
                    .toList());
        }
        return spec;
    }

    private static UpdateConfig toEnginePolicy(SwarmServiceSpec.UpdatePolicy policy) {
        var config = new UpdateConfig();
        if (policy.failureAction() != null) {
            config.withFailureAction(
                    UpdateFailureAction.valueOf(policy.failureAction().name()));
        }
        if (policy.order() != null) {
            config.withOrder(UpdateOrder.valueOf(policy.order().name()));
        }
        if (policy.parallelism() != null) {
            config.withParallelism(policy.parallelism());
        }
        if (policy.delay() != null) {
            config.withDelay(policy.delay());
        }
        if (policy.maxFailureRatio() != null) {
            config.withMaxFailureRatio(policy.maxFailureRatio().floatValue());
        }
        if (policy.monitor() != null) {
            config.withMonitor(policy.monitor());
        }
        return config;
    }

    /**
     * The inverse of {@link #toEngineSpec}: the engine's service spec back into the bounded wire record, so the
     * console can edit a service without silently dropping the groups it does not show. Null groups stay null
     * (engine default) rather than becoming empty groups with a different meaning.
     */
    static SwarmServiceSpec toWireSpec(ServiceSpec spec) {
        TaskSpec task = task(spec);
        ContainerSpec container = container(task);
        EndpointSpec endpoint = spec.getEndpointSpec();
        ServiceReplicatedModeOptions replicated = replicated(spec.getMode());
        ResourceRequirements resources = task == null ? null : task.getResources();
        return new SwarmServiceSpec(
                spec.getName(),
                wireMode(replicated),
                wireReplicas(replicated),
                image(container, spec),
                container == null ? null : container.getHostname(),
                strings(container == null ? null : container.getArgs()),
                strings(container == null ? null : container.getCommand()),
                strings(container == null ? null : container.getEnv()),
                wireMounts(container == null ? null : container.getMounts()),
                wireResources(resources),
                endpoint == null ? null : endpointSpec(endpoint),
                policy(spec.getUpdateConfig()),
                policy(spec.getRollbackConfig()));
    }

    private static TaskSpec task(ServiceSpec spec) {
        return spec.getTaskTemplate();
    }

    private static ContainerSpec container(TaskSpec task) {
        return task == null ? null : task.getContainerSpec();
    }

    private static ServiceReplicatedModeOptions replicated(ServiceModeConfig mode) {
        return mode == null ? null : mode.getReplicated();
    }

    private static SwarmServiceSpec.SwarmServiceMode wireMode(ServiceReplicatedModeOptions replicated) {
        return replicated == null
                ? SwarmServiceSpec.SwarmServiceMode.GLOBAL
                : SwarmServiceSpec.SwarmServiceMode.REPLICATED;
    }

    private static int wireReplicas(ServiceReplicatedModeOptions replicated) {
        return replicated == null ? 0 : (int) replicated.getReplicas();
    }

    private static String image(ContainerSpec container, ServiceSpec spec) {
        return container == null || container.getImage() == null ? image(spec) : container.getImage();
    }

    private static List<SwarmServiceSpec.Volume> wireMounts(List<Mount> mounts) {
        return mounts == null
                ? List.of()
                : mounts.stream().map(SwarmSpecMapping::wireMount).toList();
    }

    private static SwarmServiceSpec.Volume wireMount(Mount mount) {
        MountType mountType = mount.getType();
        return new SwarmServiceSpec.Volume(
                mount.getSource(),
                mount.getTarget(),
                mountType == null
                        ? SwarmServiceSpec.Volume.MountType.BIND
                        : SwarmServiceSpec.Volume.MountType.valueOf(mountType.name()),
                Boolean.TRUE.equals(mount.getReadOnly()));
    }

    private static SwarmServiceSpec.Resources wireResources(ResourceRequirements resources) {
        return resources == null
                ? null
                : new SwarmServiceSpec.Resources(
                        resourceSpec(resources.getLimits()), resourceSpec(resources.getReservations()));
    }

    private static List<String> strings(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    private static SwarmServiceSpec.Endpoint endpointSpec(EndpointSpec endpoint) {
        var resolution = endpoint.getMode();
        var ports = endpoint.getPorts();
        return new SwarmServiceSpec.Endpoint(
                resolution == null
                        ? SwarmServiceSpec.Endpoint.ResolutionMode.VIP
                        : SwarmServiceSpec.Endpoint.ResolutionMode.valueOf(resolution.name()),
                ports == null
                        ? List.of()
                        : ports.stream()
                                .map(port -> {
                                    var protocol = port.getProtocol();
                                    var publishMode = port.getPublishMode();
                                    return new SwarmServiceSpec.Port(
                                            port.getTargetPort(),
                                            port.getPublishedPort(),
                                            protocol == null
                                                    ? SwarmServiceSpec.Port.Protocol.TCP
                                                    : SwarmServiceSpec.Port.Protocol.valueOf(protocol.name()),
                                            publishMode == null
                                                    ? SwarmServiceSpec.Port.PublishMode.INGRESS
                                                    : SwarmServiceSpec.Port.PublishMode.valueOf(
                                                            publishMode.name().toUpperCase(Locale.ROOT)));
                                })
                                .toList());
    }

    private static SwarmServiceSpec.ResourceSpec resourceSpec(ResourceSpecs resources) {
        return resources == null
                ? null
                : new SwarmServiceSpec.ResourceSpec(
                        Objects.requireNonNullElse(resources.getNanoCPUs(), 0L),
                        Objects.requireNonNullElse(resources.getMemoryBytes(), 0L));
    }

    private static SwarmServiceSpec.UpdatePolicy policy(UpdateConfig config) {
        if (config == null) {
            return null;
        }
        var failureAction = config.getFailureAction();
        var order = config.getOrder();
        var maxFailureRatio = config.getMaxFailureRatio();
        return new SwarmServiceSpec.UpdatePolicy(
                failureAction == null
                        ? null
                        : SwarmServiceSpec.UpdatePolicy.FailureAction.valueOf(failureAction.name()),
                order == null ? null : SwarmServiceSpec.UpdatePolicy.UpdateOrder.valueOf(order.name()),
                config.getParallelism(),
                config.getDelay(),
                maxFailureRatio == null ? null : (double) maxFailureRatio,
                config.getMonitor());
    }

    /** The image a service runs, when its task template names one. */
    static String image(ServiceSpec spec) {
        var task = spec == null ? null : spec.getTaskTemplate();
        var container = task == null ? null : task.getContainerSpec();
        return container == null ? "" : Objects.requireNonNullElse(container.getImage(), "");
    }

    /** How the cluster runs the service: replicated or global. */
    static Enum<?> mode(ServiceSpec spec) {
        var mode = spec == null ? null : spec.getMode();
        return mode == null ? null : mode.getMode();
    }

    /** The number of copies a replicated service asks for; a global service has no number of its own. */
    static int replicas(ServiceSpec spec) {
        var mode = spec == null ? null : spec.getMode();
        var replicated = mode == null ? null : mode.getReplicated();
        long count = replicated == null ? 0L : replicated.getReplicas();
        return (int) count;
    }
}
