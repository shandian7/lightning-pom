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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The whole specification of one Swarm service (the Swarm API contract, old-version full shape).
 *
 * <p>The spec is a request value, never stored: the engine is the only truth about what a service is. Every
 * field group the old product exposed is here - mode and replicas, image, hostname, args, command, env,
 * volumes, resources, ports, and the update/rollback policies - because a create that omitted one would force
 * an operator to finish the job somewhere else. The wire is bounded in two ways: each list has a count ceiling
 * and each string a length ceiling, so one frame cannot carry an unbounded spec, and the fields that are
 * vocabularies are enums rather than free text, so an unknown value is refused at the edge rather than handed
 * to the engine as a guess.
 *
 * <p>A null field group means "let the engine decide"; a group present with all-null leaves means the same,
 * and the compact constructors keep the JSON shape sparse. This is the one place these bounds are declared:
 * the agent maps the record to the engine's own model without inventing limits of its own.
 */
public record SwarmServiceSpec(
        String name,
        SwarmServiceMode mode,
        int replicas,
        String image,
        String hostname,
        List<String> args,
        List<String> command,
        List<String> env,
        List<Volume> volumes,
        Resources resources,
        Endpoint endpoint,
        UpdatePolicy update,
        UpdatePolicy rollback) {

    public static final int MAX_NAME_CHARS = 128;
    public static final int MAX_HOSTNAME_CHARS = 253;
    public static final int MAX_TEXT_CHARS = 1024;
    public static final int MAX_PATH_CHARS = 2048;
    public static final int MAX_LIST_SIZE = 64;
    public static final int MAX_REPLICAS = 10_000;

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}");

    public SwarmServiceSpec {
        requireName(name);
        Objects.requireNonNull(mode, "mode");
        DockerImageRef.require(image);
        if (replicas < 0 || replicas > MAX_REPLICAS) {
            throw new IllegalArgumentException("replicas must be 0 to " + MAX_REPLICAS);
        }
        if (mode == SwarmServiceMode.GLOBAL && replicas != 0) {
            throw new IllegalArgumentException("a global service has no replica count");
        }
        if (mode == SwarmServiceMode.REPLICATED && replicas == 0) {
            throw new IllegalArgumentException("a replicated service needs at least one replica");
        }
        if (hostname != null) {
            bounded("hostname", hostname, MAX_HOSTNAME_CHARS);
        }
        args = copyStrings("args", args);
        command = copyStrings("command", command);
        env = checkedEnv(env);
        volumes = volumes == null ? List.of() : List.copyOf(volumes);
        if (volumes.size() > Volume.MAX_VOLUMES) {
            throw new IllegalArgumentException("volumes has at most " + Volume.MAX_VOLUMES + " entries");
        }
    }

    /** The one bound the request id and the record share before the name becomes an engine argument. */
    public static String requireName(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("service name is not a Swarm service name: " + name);
        }
        return name;
    }

    /**
     * The env list answers to {@link EnvironmentPolicy}, the same rulebook the service definition and the
     * command dispatch use. Each entry is {@code NAME=VALUE}, or a bare {@code NAME} that the engine fills
     * from its own environment; the list is parsed into one map, checked, and handed back unchanged, because
     * the policy judges names, sizes and platform ownership rather than the spelling a caller chose. Without
     * this the Swarm frame was the one environment-carrying request that reached a container unchecked.
     */
    private static List<String> checkedEnv(List<String> values) {
        if (values == null) {
            return List.of();
        }
        if (values.size() > MAX_LIST_SIZE) {
            throw new IllegalArgumentException("env has at most " + MAX_LIST_SIZE + " entries");
        }
        Map<String, String> environment = new LinkedHashMap<>();
        for (String entry : values) {
            bounded("env", Objects.requireNonNull(entry, "env entry"), MAX_TEXT_CHARS);
            int equals = entry.indexOf('=');
            environment.put(
                    equals < 0 ? entry : entry.substring(0, equals), equals < 0 ? "" : entry.substring(equals + 1));
        }
        EnvironmentPolicy.checked(environment);
        return List.copyOf(values);
    }

    private static List<String> copyStrings(String field, List<String> values) {
        if (values == null) {
            return List.of();
        }
        if (values.size() > MAX_LIST_SIZE) {
            throw new IllegalArgumentException(field + " has at most " + MAX_LIST_SIZE + " entries");
        }
        for (String value : values) {
            bounded(field, Objects.requireNonNull(value, field + " entry"), MAX_TEXT_CHARS);
        }
        return List.copyOf(values);
    }

    static void bounded(String field, String value, int max) {
        if (value.length() > max) {
            throw new IllegalArgumentException(field + " is at most " + max + " characters");
        }
    }

    /** How the cluster runs the service: a fixed number of copies, or one on every node. */
    public enum SwarmServiceMode {
        REPLICATED,
        GLOBAL
    }

    /** One mount: a bind path or a named volume at a target path inside the container. */
    public record Volume(String source, String target, MountType type, boolean readOnly) {
        public static final int MAX_VOLUMES = 32;

        public Volume {
            bounded("volume source", Objects.requireNonNull(source), MAX_PATH_CHARS);
            bounded("volume target", Objects.requireNonNull(target), MAX_PATH_CHARS);
            Objects.requireNonNull(type, "volume type");
            // A bind is a host path, and a relative one is resolved against the daemon's working directory -
            // a different directory on every host, so the operator's intent and the container's view quietly
            // diverge. Both spellings of an absolute host path are accepted; anything else is refused here,
            // where the request enters, rather than at the engine where it becomes a mount.
            if (type == MountType.BIND && !absoluteHostPath(source)) {
                throw new IllegalArgumentException("a bind source is an absolute host path: " + source);
            }
        }

        private static boolean absoluteHostPath(String path) {
            return path.startsWith("/") || path.startsWith("\\\\") || path.matches("^[A-Za-z]:[\\\\/].*");
        }

        public enum MountType {
            BIND,
            VOLUME,
            TMPFS
        }
    }

    /** CPU and memory ceilings or guarantees; a zero value means "not set" and is left off the wire group. */
    public record ResourceSpec(long nanoCpus, long memoryBytes) {
        public ResourceSpec {
            if (nanoCpus < 0 || memoryBytes < 0) {
                throw new IllegalArgumentException("resource quantities are non-negative");
            }
        }
    }

    public record Resources(ResourceSpec limits, ResourceSpec reservations) {}

    /** One published port. Docker's port range is 1-65535 at both ends. */
    public record Port(int targetPort, int publishedPort, Protocol protocol, PublishMode publishMode) {
        public Port {
            requirePort("targetPort", targetPort);
            requirePort("publishedPort", publishedPort);
            Objects.requireNonNull(protocol, "port protocol");
            Objects.requireNonNull(publishMode, "publish mode");
        }

        private static void requirePort(String field, int port) {
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException(field + " must be 1 to 65535");
            }
        }

        public enum Protocol {
            TCP,
            UDP,
            SCTP
        }

        /** Docker spells these lower case on the wire; the agent maps the enum name down. */
        public enum PublishMode {
            INGRESS,
            HOST
        }
    }

    public record Endpoint(ResolutionMode resolutionMode, List<Port> ports) {
        public Endpoint {
            if (ports != null && ports.size() > MAX_LIST_SIZE) {
                throw new IllegalArgumentException("ports has at most " + MAX_LIST_SIZE + " entries");
            }
            ports = ports == null ? List.of() : List.copyOf(ports);
        }

        public enum ResolutionMode {
            VIP,
            DNSRR
        }
    }

    /**
     * One rollout policy. A null member means "engine default"; the numeric members are non-negative and the
     * ratio is in [0,1], which is the range the engine accepts.
     */
    public record UpdatePolicy(
            FailureAction failureAction,
            UpdateOrder order,
            Long parallelism,
            Long delay,
            Double maxFailureRatio,
            Long monitor) {

        public UpdatePolicy {
            nonNegative("parallelism", parallelism);
            nonNegative("delay", delay);
            nonNegative("monitor", monitor);
            if (maxFailureRatio != null && (maxFailureRatio < 0 || maxFailureRatio > 1)) {
                throw new IllegalArgumentException("maxFailureRatio must be 0 to 1");
            }
        }

        private static void nonNegative(String field, Long value) {
            if (value != null && value < 0) {
                throw new IllegalArgumentException(field + " is non-negative");
            }
        }

        public enum FailureAction {
            PAUSE,
            CONTINUE,
            ROLLBACK
        }

        public enum UpdateOrder {
            STOP_FIRST,
            START_FIRST
        }
    }
}
