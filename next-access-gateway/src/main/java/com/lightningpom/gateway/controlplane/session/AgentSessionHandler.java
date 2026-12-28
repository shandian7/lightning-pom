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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.controlplane.session.ServiceSessionListener;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.session.FrameCodec;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * The agent-facing handshake and message pump.
 *
 * <p>Identity is the presented public key, never a name or an id claimed by the connecting process.
 * Knowing the key is not enough: the agent must also sign a fresh single-use nonce, which is what
 * stops a captured HELLO from being replayed by someone who only copied the public key.
 *
 * <p>A heartbeat updates the agent's last-seen row: one write per interval per machine, worth it because a
 * stale "last seen" is a lie about the fleet, the first thing an operator reads. Heartbeats are never
 * appended to the audit chain: liveness is state, not an event someone caused.
 */
public class AgentSessionHandler extends TextWebSocketHandler {

    static final long CHALLENGE_TTL_SECONDS = 30;

    /**
     * How many handshakes may be waiting for their answers at once. A fleet re-handshakes in ones and
     * twos, so a hundred is already a machine doing something unusual; a number in the hundreds is
     * somebody opening connections to never answer them, which is exactly the load this cap exists to
     * refuse. Real agents reconnect and get a slot back as soon as one frees.
     */
    static final int MAX_PENDING_HANDSHAKES = 200;

    /**
     * How long a session may sit between HELLO and its answer before the sweep retires it. Twice the
     * challenge TTL: a peer that meant to answer had two full lifetimes of the nonce to do it in.
     */
    static final long PENDING_HANDSHAKE_TTL_SECONDS = 2 * CHALLENGE_TTL_SECONDS;

    /**
     * The most agent transports this instance will hold open, authenticated or not. The pending-handshake cap
     * alone is not a connection cap: a peer that never sends a HELLO never enters {@code byTransport}, so a
     * script full of silent sockets would be invisible to it and paid for in file descriptors. Sized far above
     * any fleet an instance serves — an agent dials one long-lived socket — so a legitimate reconnect never
     * meets it, while a machine that would notice this many sockets has a number to look at.
     */
    static final int MAX_OPEN_CONNECTIONS = 2048;

    /**
     * How long a transport may stay silent before it has authenticated. The challenge itself is good for
     * {@link #CHALLENGE_TTL_SECONDS}, so one idle timeout covers the whole pre-authentication conversation
     * with room to spare — a peer that means to answer has the nonce lifetime, and one that only opened a
     * socket does not keep it until the sweep notices.
     */
    static final long PRE_AUTH_IDLE_TIMEOUT_MILLIS = 60_000;

    /**
     * The floor under an authenticated transport's idle window. The heartbeat interval is configurable and a
     * deployment may set it very small; a window of one interval would treat a single late beat as a dead
     * machine. Three intervals of slack is the same budget the command deadline gives a slow peer, and the
     * floor keeps a tightly-configured fleet from closing sockets faster than any heartbeat can defend.
     */
    static final long MIN_AUTHENTICATED_IDLE_TIMEOUT_MILLIS = 30_000;

    /** Heartbeat intervals an authenticated transport may miss before the container calls it dead. */
    static final int AUTHENTICATED_IDLE_TIMEOUT_HEARTBEATS = 3;

    static final System.Logger LOG = System.getLogger(AgentSessionHandler.class.getName());
    final AgentFrameReplies replies = new AgentFrameReplies(this);
    private final AgentSessionLifecycle lifecycle;
    private final AgentMetricsView metricsView;
    private final AgentHandshakeDriver handshake;
    private final AgentHeartbeatDriver heartbeatDriver;
    private final AgentFrameRouter router;

    final FrameCodec codec;
    final AgentStore agents;
    final SingleUseNonceStore nonces;
    final long heartbeatIntervalMillis;

    /** Optional because the handler predates upgrades and tests build it directly; production wires it. */
    AgentUpgradeReports upgradeReports = new AgentUpgradeReports() {
        @Override
        public void report(AgentRecord agent, AgentUpgradeReport report) {}

        @Override
        public void progress(AgentRecord agent, AgentUpgradeProgress progress) {}

        @Override
        public void versionSeen(AgentRecord agent, String version) {}
    };

    final CommandAbortStore aborts;
    final RunningCommandStore running;
    final TransferReconciler transferReconciler;
    final ControlPlaneMetrics metrics;
    final MetricSampleSink metricHistory;
    final AgentSessionRegistry registry;
    volatile ServiceSessionListener serviceListener = ServiceSessionListener.disabled();
    final List<BiConsumer<AgentRecord, StageExitAck>> stageExitAcks = new CopyOnWriteArrayList<>();
    final List<Consumer<AgentRecord>> agentReconnects = new CopyOnWriteArrayList<>();
    /**
     * The activity-report listeners. A function rather than a consumer because the runner is owed an
     * acknowledgement: the report is only useful if the platform says it read it, including the empty one.
     */
    final List<BiFunction<AgentRecord, StageActivity, StageActivityAck>> stageActivities = new CopyOnWriteArrayList<>();

    final Map<AgentId, AgentSession> byAgent = new ConcurrentHashMap<>();
    final Map<AgentId, Set<AgentSession>> pendingByAgent = new ConcurrentHashMap<>();
    final Map<WebSocketSession, AgentSession> byTransport = new ConcurrentHashMap<>();

    /**
     * Every transport the container has opened on this endpoint, before any frame has been read. The cap is
     * checked here rather than on HELLO because a socket that never speaks still costs the operating system a
     * descriptor; a set that only grows until close is what lets the cap be a statement about the process
     * rather than about the handshake backlog.
     */
    final Set<WebSocketSession> openTransports = ConcurrentHashMap.newKeySet();

    /** The shape the tests were built against: the counters exist, but their registry is unrecorded. */
    public AgentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler) {
        this(
                codec,
                agents,
                nonces,
                heartbeatIntervalMillis,
                aborts,
                running,
                transferReconciler,
                ControlPlaneMetrics.unrecorded(),
                MetricSampleSink.disabled());
    }

    public AgentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler,
            ControlPlaneMetrics metrics) {
        this(
                codec,
                agents,
                nonces,
                heartbeatIntervalMillis,
                aborts,
                running,
                transferReconciler,
                metrics,
                MetricSampleSink.disabled());
    }

    public AgentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler,
            ControlPlaneMetrics metrics,
            MetricSampleSink metricHistory) {
        this(
                codec,
                agents,
                nonces,
                heartbeatIntervalMillis,
                aborts,
                running,
                transferReconciler,
                metrics,
                metricHistory,
                new LocalAgentSessionRegistry(agents));
    }

    public AgentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler,
            ControlPlaneMetrics metrics,
            MetricSampleSink metricHistory,
            AgentSessionRegistry registry) {
        this.codec = codec;
        this.agents = agents;
        this.nonces = nonces;
        this.heartbeatIntervalMillis = heartbeatIntervalMillis;
        this.aborts = aborts;
        this.running = running;
        this.transferReconciler = transferReconciler;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.metricHistory = Objects.requireNonNull(metricHistory, "metricHistory");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.lifecycle = new AgentSessionLifecycle(this);
        this.metricsView = new AgentMetricsView(this);
        this.handshake = new AgentHandshakeDriver(this, lifecycle);
        this.heartbeatDriver = new AgentHeartbeatDriver(this, lifecycle);
        this.router = new AgentFrameRouter(this, lifecycle, handshake, heartbeatDriver);
    }

    /**
     * Closes the finalizer-attack window for this non-final class: a subclass cannot override finalization
     * to resurrect an instance whose constructor refused a null dependency.
     */
    @Override
    @SuppressWarnings("removal")
    protected final void finalize() {}

    /** Persists cancellation confirmations on any control-plane instance that receives the frame. */
    public void stageExitAcks(BiConsumer<AgentRecord, StageExitAck> consumer) {
        stageExitAcks.add(Objects.requireNonNull(consumer, "consumer"));
    }

    /** 认证成功后立即触发领域对账，让恢复留下的未确认取消在重连时继续收敛。 */
    public void agentReconnects(Consumer<AgentRecord> consumer) {
        agentReconnects.add(Objects.requireNonNull(consumer, "consumer"));
    }

    /** Wires the runner's own activity reports; unset, every report is acknowledged with a neutral answer. */
    public void stageActivities(BiFunction<AgentRecord, StageActivity, StageActivityAck> listener) {
        stageActivities.add(Objects.requireNonNull(listener, "listener"));
    }

    /** Wires the service-domain reconcile/mirror hooks; unset, the handler neither reconciles nor mirrors. */
    public void serviceListener(ServiceSessionListener listener) {
        this.serviceListener = Objects.requireNonNull(listener, "listener");
    }

    /**
     * Admits one transport, or refuses it when this instance is already holding the ceiling.
     *
     * <p>This runs before the first frame, the only moment a socket that never intends to handshake can be
     * told apart from one that has not started yet, and the only moment refusing it is cheap. The
     * pre-authentication idle timeout is applied here; {@link #answer} applies the authenticated one later.
     */
    @Override
    public void afterConnectionEstablished(WebSocketSession transport) {
        if (openTransports.size() >= MAX_OPEN_CONNECTIONS) {
            // Only the count is logged: the transport id is assigned by the container and its remote address is
            // an unauthenticated peer's own claim, so neither belongs in an operator-facing line about a cap.
            LOG.log(
                    System.Logger.Level.WARNING,
                    "refusing an agent transport: " + openTransports.size() + " connections are already open ("
                            + MAX_OPEN_CONNECTIONS + " allowed)");
            lifecycle.closeRejected(transport);
            return;
        }
        openTransports.add(transport);
        lifecycle.applyIdleTimeout(transport, AgentSessionHandler.PRE_AUTH_IDLE_TIMEOUT_MILLIS);
    }

    /** Wired by the upgrade configuration; the no-op default keeps direct constructions valid. */
    public void setUpgradeReports(AgentUpgradeReports reports) {
        this.upgradeReports = reports;
    }

    /** The sender seam: the two control-plane frames are named here so the discriminator has both ends. */
    void sendServiceDefinition(AgentSession session, ServiceDefinitionFrame frame) {
        session.send(MsgType.SERVICE_DEFINITION, frame);
    }

    void sendServiceDesiredState(AgentSession session, ServiceDesiredStateFrame frame) {
        session.send(MsgType.SERVICE_DESIRED_STATE, frame);
    }

    public Optional<AgentSession> sessionFor(AgentId id) {
        return Optional.ofNullable(byAgent.get(id));
    }

    /** Authenticated sessions this instance is holding; read by the {@code lightningpom.agent.sessions.active} gauge. */
    public int activeSessionCount() {
        return byAgent.size();
    }

    /**
     * Transports the container has opened on this endpoint, including the ones still handshaking. This is the
     * map's own size rather than a counter kept beside it, so the gauge cannot drift from the cap's answer.
     */
    public int openConnectionCount() {
        return openTransports.size();
    }

    @Override
    protected void handleTextMessage(WebSocketSession transport, TextMessage message) {
        router.handle(transport, message);
    }

    public List<AgentResource> agentResources(TenantId tenant, List<UUID> agentIds) {
        return metricsView.agentResources(tenant, agentIds);
    }

    public double averageCpuPercent() {
        return metricsView.averageCpuPercent();
    }

    public double averageMemoryUsedRatio() {
        return metricsView.averageMemoryUsedRatio();
    }

    public double averageDiskUsedRatio() {
        return metricsView.averageDiskUsedRatio();
    }

    public double averageLoad1() {
        return metricsView.averageLoad1();
    }

    public double averageProcessCount() {
        return metricsView.averageProcessCount();
    }

    public long metricsSamples() {
        return metricsView.metricsSamples();
    }

    @Override
    public void afterConnectionClosed(WebSocketSession transport, CloseStatus status) {
        lifecycle.afterConnectionClosed(transport, status);
    }

    public void closeTenant(TenantId tenant, String reason) {
        lifecycle.closeTenant(tenant, reason);
    }

    void reject(WebSocketSession transport, ErrorCode code, String reason) {
        lifecycle.reject(transport, code, reason);
    }

    public List<AgentSession> sessionsForAgent(AgentId id) {
        return lifecycle.sessionsForAgent(id);
    }

    public void disconnectLocal(AgentId id, String reason) {
        lifecycle.disconnectLocal(id, reason);
    }

    public void disconnectLocal(AgentId id, String sessionId, long generation, String reason) {
        lifecycle.disconnectLocal(id, sessionId, generation, reason);
    }
}
