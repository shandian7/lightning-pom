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

import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.agent.file.ServiceStateStore;
import com.lightningpom.agent.upgrade.AgentVersion;
import com.lightningpom.agent.upgrade.UpgradeConfig;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerSwarmDaemon;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.OpaqueBytes;
import java.net.URI;
import java.net.http.WebSocket;
import java.security.PrivateKey;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Outbound agent session over the JDK's own WebSocket client, so it ships as a self-contained image to
 * machines we do not administer. This class is the public surface: {@link AgentSessionLifecycle} owns dialing
 * and the reconnect loop, {@link AgentFrameSender} the outbound queue, {@link AgentFrameDispatcher} the routing.
 */
public final class AgentSessionClient implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    /**
     * What this build calls itself in HELLO and in an enrollment request; read from the installation this
     * process runs from, because a hard-coded version made every upgrade unsatisfiable.
     */
    public static String agentVersion() {
        return AgentVersion.current();
    }

    private final AgentSessionLifecycle lifecycle;

    public AgentSessionClient(URI endpoint, String agentName, OpaqueBytes publicKey, PrivateKey privateKey) {
        this(endpoint, agentName, publicKey, privateKey, AgentFileRoles.disabled());
    }

    /** Execution-policy door with file access disabled. */
    public AgentSessionClient(
            URI endpoint, String agentName, OpaqueBytes publicKey, PrivateKey privateKey, ExecutionPolicy policy) {
        this(AgentSessionSettings.observeOnly(
                endpoint, agentName, publicKey, privateKey, AgentFileRoles.disabled(), policy));
    }

    public AgentSessionClient(
            URI endpoint, String agentName, OpaqueBytes publicKey, PrivateKey privateKey, AgentFileRoles files) {
        this(AgentSessionSettings.observeOnly(
                endpoint, agentName, publicKey, privateKey, files, AgentSessionSettings.defaultPolicy()));
    }

    /**
     * The execution policy door for a client that has nothing else to advertise: these are the roots and the
     * mode this machine actually enforces, and no daemons exist. Every other caller keeps the observe-only
     * default, which is why a session that may be sent a root-scoped dispatch says so here rather than on the
     * wire - a peer cannot ask for the capability, and a machine that has not configured it must not claim it.
     */
    public AgentSessionClient(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            ExecutionPolicy policy) {
        this(AgentSessionSettings.observeOnly(endpoint, agentName, publicKey, privateKey, files, policy));
    }

    /** A non-null daemon is the capability: the agent only advertises what it can actually ask. */
    public AgentSessionClient(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker) {
        this(AgentSessionSettings.withDaemons(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                docker,
                null,
                null,
                AgentSessionSettings.defaultPolicy()));
    }

    /**
     * The runner's door: a non-null build daemon is the {@code build} capability, the same rule the docker
     * daemon follows. An agent passes null and never advertises it.
     */
    public AgentSessionClient(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            BuildDaemon build) {
        this(AgentSessionSettings.withDaemons(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                docker,
                build,
                null,
                AgentSessionSettings.defaultPolicy()));
    }

    /**
     * The Swarm door: a non-null swarm daemon is the {@code docker.swarm} capability, the same rule the docker
     * and build daemons follow. It says this agent knows the Swarm frames; it does not say this machine is a
     * Swarm manager, which is the engine's answer to give.
     */
    public AgentSessionClient(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            BuildDaemon build,
            DockerSwarmDaemon swarm) {
        this(AgentSessionSettings.withDaemons(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                docker,
                build,
                swarm,
                AgentSessionSettings.defaultPolicy()));
    }

    /**
     * The service log door: a store rooted in the agent's data directory is what makes the log tails real. A
     * client built without one keeps working and drops service output, which is what every older test wants.
     */
    public AgentSessionClient(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            BuildDaemon build,
            DockerSwarmDaemon swarm,
            ServiceLogStore serviceLogs) {
        this(AgentSessionSettings.withStores(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                docker,
                build,
                swarm,
                serviceLogs,
                ServiceStateStore.disabled(),
                null,
                AgentSessionSettings.defaultPolicy()));
    }

    /**
     * The durable service cache: a state store rooted in the agent's data directory. A client built
     * without one keeps the in-memory cache only, which is what every older test wants.
     */
    public AgentSessionClient(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            DockerDaemon docker,
            BuildDaemon build,
            DockerSwarmDaemon swarm,
            ServiceLogStore serviceLogs,
            ServiceStateStore serviceState) {
        this(AgentSessionSettings.withStores(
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
                null,
                AgentSessionSettings.defaultPolicy()));
    }

    /** The two injectable sinks, with no daemons and no stores - the shape the oldest callers use. */
    public AgentSessionClient(
            URI endpoint,
            String agentName,
            OpaqueBytes publicKey,
            PrivateKey privateKey,
            AgentFileRoles files,
            Consumer<String> warningSink,
            Consumer<String> recoverySink) {
        this(AgentSessionSettings.withSinks(
                endpoint,
                agentName,
                publicKey,
                privateKey,
                files,
                warningSink,
                recoverySink,
                AgentSessionSettings.defaultPolicy()));
    }

    /**
     * The self-upgrade door: a non-null config carries the local anchor and the helper's restart shape.
     * The daemon builds it from settings; every other caller passes null and never advertises {@code agent.upgrade}.
     */
    public AgentSessionClient(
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
            UpgradeConfig upgradeConfig) {
        this(AgentSessionSettings.withStores(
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
                AgentSessionSettings.defaultPolicy()));
    }

    /**
     * The execution policy door, in the shape the daemon uses: it passes the policy built from its own local
     * settings while every other caller keeps the observe-only default. Roots and mode are a decision this
     * machine makes; no frame on the wire can reach this constructor.
     */
    public AgentSessionClient(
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
        this(AgentSessionSettings.full(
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
                message -> LOG.log(System.Logger.Level.WARNING, message),
                message -> LOG.log(System.Logger.Level.INFO, message),
                policy));
    }

    /** The full door: every capability plus both injectable sinks and the machine's own execution policy. */
    public AgentSessionClient(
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
        this(AgentSessionSettings.full(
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
                policy));
    }

    private AgentSessionClient(AgentSessionSettings settings) {
        this.lifecycle = new AgentSessionLifecycle(
                settings.endpoint(),
                settings.agentName(),
                settings.publicKey(),
                settings.privateKey(),
                settings.files(),
                settings.docker(),
                settings.swarm(),
                settings.build(),
                settings.serviceLogs(),
                settings.serviceState(),
                settings.upgradeConfig(),
                Objects.requireNonNull(settings.warningSink(), "warningSink"),
                Objects.requireNonNull(settings.recoverySink(), "recoverySink"),
                Objects.requireNonNull(settings.policy(), "policy"));
    }

    /**
     * Opens the session once and returns after the control plane accepted the signed challenge.
     */
    public HelloAck connect(Duration attemptTimeout) {
        return lifecycle.connect(attemptTimeout);
    }

    /**
     * Opens the session, retrying with backoff. Reconnecting needs no re-enrollment: identity is the
     * key pair, so the control plane resolves the same agent row on every attempt.
     */
    public HelloAck connect(Duration attemptTimeout, int maxAttempts, ReconnectPolicy policy) {
        return lifecycle.connect(attemptTimeout, maxAttempts, policy);
    }

    public HelloAck acknowledged() {
        return lifecycle.acknowledged();
    }

    /**
     * Sends one heartbeat and returns the control plane's echo, proving the session is still served.
     */
    public Heartbeat heartbeat(long uptimeMillis) {
        return lifecycle.heartbeat(uptimeMillis);
    }

    /** Sends one host resource sample; a lost frame costs one interval and the next sample replaces it. */
    public void nodeMetrics(NodeMetrics metrics) {
        lifecycle.nodeMetrics(metrics);
    }

    /** Reports the stages this machine is still running, including an empty list. */
    public void stageActivity() {
        lifecycle.stageActivity();
    }

    /**
     * Returns once this session is over, however it ended: the control plane closed it, the network
     * dropped, or the transport failed. A supervisor waits on this instead of guessing liveness.
     */
    public void awaitSessionEnd() {
        lifecycle.awaitSessionEnd();
    }

    /** Closes the session and every resource the connection lifecycle owns. */
    @Override
    public void close() {
        lifecycle.close();
    }

    /**
     * The deadline is a parameter so the abandoned-send path can be proven without waiting the production five
     * seconds; kept here because it is the transport rule a test of this class names.
     */
    static void sendWithDeadline(WebSocket current, String text, long timeoutMillis) {
        AgentFrameSender.sendWithDeadline(current, text, timeoutMillis);
    }
}
