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
        var task = spec.getTaskTemplate();
        var container = task == null ? null : task.getContainerSpec();
        var resources = task == null ? null : task.getResources();
        var endpoint = spec.getEndpointSpec();
        var replicated = spec.getMode() == null ? null : spec.getMode().getReplicated();
        return new SwarmServiceSpec(
                spec.getName(),
                replicated == null
                        ? SwarmServiceSpec.SwarmServiceMode.GLOBAL
                        : SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                replicated == null ? 0 : (int) replicated.getReplicas(),
                container == null || container.getImage() == null ? image(spec) : container.getImage(),
                container == null ? null : container.getHostname(),
                strings(container == null ? null : container.getArgs()),
                strings(container == null ? null : container.getCommand()),
                strings(container == null ? null : container.getEnv()),
                container == null || container.getMounts() == null
                        ? List.of()
                        : container.getMounts().stream()
                                .map(mount -> new SwarmServiceSpec.Volume(
                                        mount.getSource(),
                                        mount.getTarget(),
                                        mount.getType() == null
                                                ? SwarmServiceSpec.Volume.MountType.BIND
                                                : SwarmServiceSpec.Volume.MountType.valueOf(
                                                        mount.getType().name()),
                                        Boolean.TRUE.equals(mount.getReadOnly())))
                                .toList(),
                resources == null
                        ? null
                        : new SwarmServiceSpec.Resources(
                                resourceSpec(resources.getLimits()), resourceSpec(resources.getReservations())),
                endpoint == null
                        ? null
                        : new SwarmServiceSpec.Endpoint(
                                endpoint.getMode() == null
                                        ? SwarmServiceSpec.Endpoint.ResolutionMode.VIP
                                        : SwarmServiceSpec.Endpoint.ResolutionMode.valueOf(
                                                endpoint.getMode().name()),
                                endpoint.getPorts() == null
                                        ? List.of()
                                        : endpoint.getPorts().stream()
                                                .map(port -> new SwarmServiceSpec.Port(
                                                        port.getTargetPort(),
                                                        port.getPublishedPort(),
                                                        port.getProtocol() == null
                                                                ? SwarmServiceSpec.Port.Protocol.TCP
                                                                : SwarmServiceSpec.Port.Protocol.valueOf(
                                                                        port.getProtocol()
                                                                                .name()),
                                                        port.getPublishMode() == null
                                                                ? SwarmServiceSpec.Port.PublishMode.INGRESS
                                                                : SwarmServiceSpec.Port.PublishMode.valueOf(
                                                                        port.getPublishMode()
                                                                                .name()
                                                                                .toUpperCase(Locale.ROOT))))
                                                .toList()),
                policy(spec.getUpdateConfig()),
                policy(spec.getRollbackConfig()));
    }

    private static List<String> strings(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    private static SwarmServiceSpec.ResourceSpec resourceSpec(ResourceSpecs resources) {
        return resources == null
                ? null
                : new SwarmServiceSpec.ResourceSpec(resources.getNanoCPUs(), resources.getMemoryBytes());
    }

    private static SwarmServiceSpec.UpdatePolicy policy(UpdateConfig config) {
        if (config == null) {
            return null;
        }
        return new SwarmServiceSpec.UpdatePolicy(
                config.getFailureAction() == null
                        ? null
                        : SwarmServiceSpec.UpdatePolicy.FailureAction.valueOf(
                                config.getFailureAction().name()),
                config.getOrder() == null
                        ? null
                        : SwarmServiceSpec.UpdatePolicy.UpdateOrder.valueOf(
                                config.getOrder().name()),
                config.getParallelism(),
                config.getDelay(),
                config.getMaxFailureRatio() == null ? null : (double) config.getMaxFailureRatio(),
                config.getMonitor());
    }

    /** The image a service runs, when its task template names one. */
    static String image(ServiceSpec spec) {
        if (spec == null
                || spec.getTaskTemplate() == null
                || spec.getTaskTemplate().getContainerSpec() == null) {
            return "";
        }
        return Objects.requireNonNullElse(
                spec.getTaskTemplate().getContainerSpec().getImage(), "");
    }

    /** How the cluster runs the service: replicated or global. */
    static Enum<?> mode(ServiceSpec spec) {
        if (spec == null || spec.getMode() == null) {
            return null;
        }
        return spec.getMode().getMode();
    }

    /** The number of copies a replicated service asks for; a global service has no number of its own. */
    static int replicas(ServiceSpec spec) {
        if (spec == null || spec.getMode() == null || spec.getMode().getReplicated() == null) {
            return 0;
        }
        return (int) spec.getMode().getReplicated().getReplicas();
    }
}
