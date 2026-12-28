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
package com.lightningpom.agent.session;

import com.lightningpom.agent.exec.ExecRoots;
import com.lightningpom.agent.exec.ExecutionEnvironment;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.agent.file.ServiceStateStore;
import com.lightningpom.agent.upgrade.UpgradeConfig;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerSwarmDaemon;
import com.lightningpom.protocol.OpaqueBytes;
import java.net.URI;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * The dependency bundle every {@link AgentSessionClient} constructor assembles. The many public doors differ only
 * in which capabilities they carry; this record names those differences once so each constructor can delegate
 * without repeating the observe-only defaults.
 */
record AgentSessionSettings(
        URI endpoint,
        String agentName,
        OpaqueBytes publicKey,
        PrivateKey privateKey,
        AgentFileRoles files,
        DockerDaemon docker,
        BuildDaemon build,
        DockerSwarmDaemon swarm,
        ServiceLogStore serviceLogs,
        ServiceStateStore serviceState,
        UpgradeConfig upgradeConfig,
        Consumer<String> warningSink,
        Consumer<String> recoverySink,
        ExecutionPolicy policy) {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    /** The observe-only door: no daemons, no stores, no upgrade; roots disabled and nothing refused. */
    static AgentSessionSettings observeOnly(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            ExecutionPolicy policy) {
        return new AgentSessionSettings(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                null,
                null,
                null,
                ServiceLogStore.disabled(),
                ServiceStateStore.disabled(),
                null,
                warnSink(),
                infoSink(),
                policy);
    }

    /** The daemon doors: the capabilities the caller actually has, with disabled stores and no upgrade. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    static AgentSessionSettings withDaemons(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            BuildDaemon build,
            DockerSwarmDaemon swarm,
            ExecutionPolicy policy) {
        return new AgentSessionSettings(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                docker,
                build,
                swarm,
                ServiceLogStore.disabled(),
                ServiceStateStore.disabled(),
                null,
                warnSink(),
                infoSink(),
                policy);
    }

    /** The store doors, with default sinks: durable logs and/or state, and optionally the upgrade anchor. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    static AgentSessionSettings withStores(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            BuildDaemon build,
            DockerSwarmDaemon swarm,
            ServiceLogStore serviceLogs,
            ServiceStateStore serviceState,
            UpgradeConfig upgradeConfig,
            ExecutionPolicy policy) {
        return full(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                docker,
                build,
                swarm,
                serviceLogs,
                serviceState,
                upgradeConfig,
                warnSink(),
                infoSink(),
                policy);
    }

    /** The two injectable sinks, with no daemons and no stores - the shape the oldest callers use. */
    static AgentSessionSettings withSinks(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            Consumer<String> warningSink,
            Consumer<String> recoverySink,
            ExecutionPolicy policy) {
        return new AgentSessionSettings(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                null,
                null,
                null,
                ServiceLogStore.disabled(),
                ServiceStateStore.disabled(),
                null,
                warningSink,
                recoverySink,
                policy);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    static AgentSessionSettings full(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            BuildDaemon build,
            DockerSwarmDaemon swarm,
            ServiceLogStore serviceLogs,
            ServiceStateStore serviceState,
            UpgradeConfig upgradeConfig,
            Consumer<String> warningSink,
            Consumer<String> recoverySink,
            ExecutionPolicy policy) {
        return new AgentSessionSettings(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                docker,
                build,
                swarm,
                serviceLogs,
                serviceState,
                upgradeConfig,
                warningSink,
                recoverySink,
                policy);
    }

    /** The observe-only policy: the environment is narrowed, and nothing is refused. */
    static ExecutionPolicy defaultPolicy() {
        return ExecutionPolicy.shadowing(
                ExecRoots.disabled(),
                ExecutionEnvironment.baseline(),
                Clock.systemUTC().instant().plus(Duration.ofDays(30)));
    }

    private static Consumer<String> warnSink() {
        return message -> LOG.log(System.Logger.Level.WARNING, message);
    }

    private static Consumer<String> infoSink() {
        return message -> LOG.log(System.Logger.Level.INFO, message);
    }
}
