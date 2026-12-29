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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.platform.controlplane.logging.LogLabels;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.InvalidFrameException;
import jakarta.websocket.Session;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;

/** Transport registry, close paths, idle windows and refusal frames of the agent session handler. */
final class AgentSessionLifecycle {

    private final AgentSessionHandler handler;

    AgentSessionLifecycle(AgentSessionHandler handler) {
        this.handler = handler;
    }

    /**
     * The idle window an authenticated transport gets: enough missed heartbeats to survive a pause, with a
     * floor that keeps a short configured interval from closing a healthy socket between two beats.
     */
    long authenticatedIdleTimeoutMillis() {
        return Math.max(
                AgentSessionHandler.AUTHENTICATED_IDLE_TIMEOUT_HEARTBEATS * handler.heartbeatIntervalMillis,
                AgentSessionHandler.MIN_AUTHENTICATED_IDLE_TIMEOUT_MILLIS);
    }

    /**
     * Applies an idle timeout to the native session behind the Spring adapter.
     *
     * <p>{@link WebSocketSession} itself has no idle setting; the value belongs to the container's session,
     * which a native adapter exposes. Without one — a test stand-in, or an adapter that has not attached its
     * session yet — the container's default stays, still bounded by the caps and deadlines; a debug line is enough.
     */
    // PMD.CloseResource: the native session belongs to the Spring WebSocket transport; this method only
    // adjusts its idle timeout, while afterConnectionClosed and the container own closing it.
    @SuppressWarnings("PMD.CloseResource")
    void applyIdleTimeout(WebSocketSession transport, long millis) {
        try {
            if (transport instanceof NativeWebSocketSession adapter
                    && adapter.getNativeSession() instanceof Session nativeSession) {
                nativeSession.setMaxIdleTimeout(millis);
            }
        } catch (UnsupportedOperationException | IllegalStateException _) {
            handler.LOG.log(
                    System.Logger.Level.DEBUG,
                    () -> "could not set the transport idle timeout to " + millis + " ms on this transport");
        }
    }

    public void afterConnectionClosed(WebSocketSession transport, CloseStatus status) {
        // The slot is returned before anything else: the close hook is the only place that sees every
        // connection end, including the ones that never got as far as HELLO, and a set that missed one would
        // take the cap down permanently with it.
        handler.openTransports.remove(transport);
        AgentSession session = handler.byTransport.remove(transport);
        if (session != null) {
            cleanupSession(session);
            session.shutdown();
        }
        // A silent close is the one event an operator cannot reconstruct from the chain: the machine
        // simply stops answering, and the next thing anybody sees is a timeout on a command that will
        // never arrive. One structured line per close is enough for a log-based alert to count agents
        // dropping off, without inventing a second source of truth about who is connected.
        String agent = session == null ? "unauthenticated" : session.agent().name();
        boolean authenticated = session != null && session.isAuthenticated();
        System.getLogger(AgentSessionHandler.class.getName())
                .log(
                        System.Logger.Level.WARNING,
                        "AGENT_SESSION_CLOSED agent=" + LogLabels.safe(agent)
                                + " status=" + status.getCode()
                                + " authenticated=" + authenticated
                                + " reason="
                                + LogLabels.safe(status.getReason()));
        // The same fact as the line above, in a shape a monitor can scrape. The log keeps the peer's own
        // reason text; the meter tags only the close code and whether the peer had authenticated, because a
        // free-text tag would let a peer mint meters.
        handler.metrics.sessionClosed(status.getCode(), authenticated);
    }

    /**
     * Closes every live and pending session standing in {@code tenant}, with the reason carried on the close
     * frame. Used when the tenant is suspended: the command sockets must stop with it, not drift until their
     * own heartbeat gap. Closing the transport drives the usual {@link #afterConnectionClosed} cleanup, so
     * the slot maps shrink here rather than by a second bookkeeping path.
     */
    public void closeTenant(TenantId tenant, String reason) {
        handler.byAgent.forEach((_id, session) -> {
            if (session.agent().tenant().equals(tenant)) {
                session.closeForPolicyReason(reason);
            }
        });
        handler.pendingByAgent.forEach((_id, sessions) -> sessions.forEach(session -> {
            if (session.agent().tenant().equals(tenant)) {
                session.closeForPolicyReason(reason);
            }
        }));
    }

    void reject(WebSocketSession transport, ErrorCode code, String reason) {
        try {
            transport.sendMessage(new TextMessage(handler.codec.encode(
                    ProtocolVersion.CURRENT, MsgType.ERROR, 0, Instant.now(), new ErrorFrame(code, reason, null))));
            transport.close(CloseStatus.NOT_ACCEPTABLE);
        } catch (IOException | InvalidFrameException _) {
            closeQuietly(transport);
        }
    }

    void rejectSession(AgentSession session, ErrorCode code, String reason) {
        session.sendError(code, reason);
        cleanupSession(session);
        session.closeQuietly();
    }

    void addPending(AgentSession session) {
        handler.pendingByAgent
                .computeIfAbsent(session.agent().id(), _ -> ConcurrentHashMap.newKeySet())
                .add(session);
    }

    void removePending(AgentSession session) {
        Set<AgentSession> pending = handler.pendingByAgent.get(session.agent().id());
        if (pending != null) {
            pending.remove(session);
            if (pending.isEmpty()) {
                handler.pendingByAgent.remove(session.agent().id(), pending);
            }
        }
    }

    void cleanupSession(AgentSession session) {
        handler.byAgent.remove(session.agent().id(), session);
        removePending(session);
        AgentSessionRegistry.Route route = session.route();
        if (route != null) {
            try {
                handler.registry.close(
                        route.tenant(), route.agent(), route.sessionId(), route.ownerInstanceId(), route.generation());
            } catch (RuntimeException closeFailed) {
                handler.LOG.log(
                        System.Logger.Level.WARNING, "could not close the shared agent-session route", closeFailed);
            }
        }
    }

    /** All local pending and active sockets for one agent, used by revocation. */
    public List<AgentSession> sessionsForAgent(AgentId id) {
        List<AgentSession> sessions = new ArrayList<>();
        AgentSession active = handler.byAgent.get(id);
        if (active != null) {
            sessions.add(active);
        }
        Set<AgentSession> pending = handler.pendingByAgent.get(id);
        if (pending != null) {
            sessions.addAll(pending);
        }
        return List.copyOf(sessions);
    }

    public void disconnectLocal(AgentId id, String reason) {
        for (AgentSession session : sessionsForAgent(id)) {
            cleanupSession(session);
            session.closeForPolicyReason(reason);
        }
    }

    public void disconnectLocal(AgentId id, String sessionId, long generation, String reason) {
        for (AgentSession session : sessionsForAgent(id)) {
            AgentSessionRegistry.Route route = session.route();
            if (route != null && route.sessionId().equals(sessionId) && route.generation() == generation) {
                cleanupSession(session);
                session.closeForPolicyReason(reason);
            }
        }
    }

    static void closeQuietly(WebSocketSession transport) {
        try {
            transport.close();
        } catch (IOException bestEffortFailure) {
            // already closed

            System.getLogger(AgentSessionHandler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /** Refuses a transport that was never admitted, saying why with the one status a refusal uses. */
    static void closeRejected(WebSocketSession transport) {
        try {
            transport.close(CloseStatus.NOT_ACCEPTABLE);
        } catch (IOException _) {
            closeQuietly(transport);
        }
    }
}
