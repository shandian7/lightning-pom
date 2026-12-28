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
package com.lightningpom.asset.controlplane.terminal;

import com.lightningpom.asset.core.terminal.TerminalTicket;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.core.terminal.TerminalToken;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The terminal WebSocket: a ticket is consumed once, one SSH PTY is opened, and the session lasts until the
 * remote shell ends, the idle/absolute timer fires, the page closes it, or the asset is deleted.
 *
 * <p>Both audit events are written inside {@link UnitOfWork}, the same boundary every use case uses: the
 * chain's head is a shared row, so an append outside a transaction races other operators and breaks the
 * link. What is audited is the session - open when the shell is ready, close with its duration and outcome.
 * Keystrokes are deliberately not recorded.
 *
 * <p>The open/close path is one state machine under one lock, carried by {@link TerminalSessionState}: a
 * WebSocket that closes while the SSH connect is still in flight leaves no {@code terminal.open} without a
 * matching close and no live PTY. This class keeps the socket lifecycle, the tenant-status cache and the
 * three virtual-thread acquisitions.
 */
public final class TerminalWebSocketHandler extends TextWebSocketHandler implements TerminalSessionCloser {

    public static final String OPEN_ACTION = "terminal.open";
    public static final String CLOSE_ACTION = "terminal.close";
    private static final Duration TENANT_STATUS_TTL = Duration.ofSeconds(1);

    static final String PRINCIPAL_ATTRIBUTE = "terminal-principal";
    static final String ASSET_ATTRIBUTE = "terminal-asset";
    static final String CLIENT_IP_ATTRIBUTE = "terminal-client-ip";
    static final String USER_AGENT_ATTRIBUTE = "terminal-user-agent";

    private static final Logger log = LoggerFactory.getLogger(TerminalWebSocketHandler.class);

    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final TerminalTicketStore tickets;
    private final TerminalRegistry registry;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;
    private final TenantStore tenants;
    private final Duration idleTimeout;
    private final Duration maxDuration;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, TerminalSessionState> states = new ConcurrentHashMap<>();
    private final Map<TenantId, Set<String>> sessionsByTenant = new ConcurrentHashMap<>();
    private final Map<TenantId, CachedTenantStatus> tenantStatuses = new ConcurrentHashMap<>();

    public TerminalWebSocketHandler(
            AssetStore assets,
            AssetSecretCipher cipher,
            TerminalTicketStore tickets,
            TerminalRegistry registry,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            TenantStore tenants,
            Duration idleTimeout,
            Duration maxDuration) {
        this.assets = assets;
        this.cipher = cipher;
        this.tickets = tickets;
        this.registry = registry;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.sessions = sessions;
        this.tenants = tenants;
        this.idleTimeout = idleTimeout;
        this.maxDuration = maxDuration;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        Principal caller = (Principal) session.getAttributes().get(PRINCIPAL_ATTRIBUTE);
        UUID assetId = (UUID) session.getAttributes().get(ASSET_ATTRIBUTE);
        String token = ticketOf(session);
        if (caller == null || assetId == null || token == null) {
            fail(session, "TERMINAL_TICKET_EXPIRED", "the ticket is missing from this connection");
            return;
        }
        Optional<TerminalTicket> consumed = tickets.consume(TerminalToken.digest(token), Instant.now());
        if (consumed.isEmpty()
                || !caller.tenant().equals(consumed.get().tenant())
                || !caller.id().equals(consumed.get().userId())
                || !assetId.equals(consumed.get().assetId())) {
            fail(session, "TERMINAL_TICKET_EXPIRED", "the ticket is not valid for this session");
            return;
        }
        Optional<Asset> found = assets.find(caller.tenant(), assetId);
        if (found.isEmpty()) {
            fail(session, "NOT_FOUND", "no such asset");
            return;
        }
        if (tenants.statusOf(caller.tenant()) == TenantStatus.SUSPENDED) {
            fail(session, "TENANT_SUSPENDED", "this tenant is suspended");
            return;
        }
        if (!registry.acquire(caller.tenant(), caller.id())) {
            fail(session, "TERMINAL_LIMIT", "no terminal slot is free for this account on this instance");
            return;
        }
        // Bounded buffering with a send deadline: a client that stops reading cannot make this process grow
        // without limit, and a send that cannot complete closes the socket instead of queueing forever.
        WebSocketSession outbound = new ConcurrentWebSocketSessionDecorator(session, 10_000, 512 * 1024);
        TerminalSessionState state = new TerminalSessionState(
                this,
                caller,
                found.get(),
                session,
                outbound,
                consumed.get().sessionDigest(),
                cipher,
                sessions,
                idleTimeout,
                maxDuration);
        register(state, caller.tenant());
        // The tenant may have been suspended between the first status read and registry acquisition.
        if (tenants.statusOf(caller.tenant()) == TenantStatus.SUSPENDED) {
            state.fail("TENANT_SUSPENDED", "this tenant is suspended");
            return;
        }
        startTerminal(state::run, session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        TerminalSessionState state = states.get(session.getId());
        if (state == null || state.isClosed()) {
            return;
        }
        try {
            JsonNode frame = mapper.readTree(message.getPayload());
            String type = frame.path("type").asString("");
            if ("input".equals(type)) {
                String data = frame.path("data").asString("");
                if (!data.isEmpty()) {
                    state.touch();
                    state.write(data);
                }
            } else if ("resize".equals(type)) {
                int columns = frame.path("cols").asInt(0);
                int rows = frame.path("rows").asInt(0);
                if (columns > 0 && rows > 0) {
                    state.touch();
                    state.resize(columns, rows);
                }
            }
        } catch (RuntimeException e) {
            state.fail("INVALID_REQUEST", "the terminal frame could not be read");
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        TerminalSessionState state = states.get(session.getId());
        if (state != null) {
            state.close("closed");
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        TerminalSessionState state = states.get(session.getId());
        if (state != null) {
            state.close("closed");
        }
    }

    @Override
    public void closeAll(TenantId tenant, UUID assetId, String reason) {
        for (String sessionId : sessionsByTenant.getOrDefault(tenant, Set.of())) {
            TerminalSessionState state = states.get(sessionId);
            if (state != null && state.asset().id().equals(assetId)) {
                state.close(reason);
            }
        }
    }

    @Override
    public void closeTenant(TenantId tenant, String reason) {
        for (String sessionId : sessionsByTenant.getOrDefault(tenant, Set.of())) {
            TerminalSessionState state = states.get(sessionId);
            if (state != null) {
                send(state.outbound(), Map.of("type", "exit", "code", -1, "reason", reason));
                state.close(reason);
            }
        }
    }

    boolean isTenantSuspended(TenantId tenant) {
        CachedTenantStatus cached = tenantStatuses.get(tenant);
        long now = System.nanoTime();
        if (cached != null && Duration.ofNanos(now - cached.checkedAtNanos()).compareTo(TENANT_STATUS_TTL) < 0) {
            return cached.suspended();
        }
        // A transient database failure must not masquerade as suspension. The local close path still runs
        // immediately after the status commit, and this node retries after the short TTL.
        boolean suspended = tenants.isSuspendedSafely(
                tenant,
                unavailable -> log.warn("cannot read tenant {} status for terminal supervision", tenant, unavailable));
        tenantStatuses.put(tenant, new CachedTenantStatus(suspended, now));
        return suspended;
    }

    private record CachedTenantStatus(boolean suspended, long checkedAtNanos) {}

    void register(TerminalSessionState state, TenantId tenant) {
        states.put(state.sessionId(), state);
        sessionsByTenant
                .computeIfAbsent(tenant, ignored -> ConcurrentHashMap.newKeySet())
                .add(state.sessionId());
    }

    void unregister(TerminalSessionState state, TenantId tenant) {
        registry.release(tenant, state.userId());
        states.remove(state.sessionId(), state);
        Set<String> tenantSessions = sessionsByTenant.get(tenant);
        if (tenantSessions != null) {
            tenantSessions.remove(state.sessionId());
            if (tenantSessions.isEmpty()) {
                sessionsByTenant.remove(tenant, tenantSessions);
            }
        }
        try {
            if (state.outbound().isOpen()) {
                state.outbound().close(CloseStatus.NORMAL);
            }
        } catch (IOException bestEffortFailure) {
            // already closed

            System.getLogger(TerminalWebSocketHandler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /** The terminal session thread: it ends with the WebSocket, which is what ends the pumps. */
    void startTerminal(Runnable task, String sessionId) {
        Thread.ofVirtual().name("terminal-" + sessionId).start(task);
    }

    /** The two output pumps; each ends at stream EOF, which the wait loop reports as the exit. */
    void startPumps(Runnable stdoutPump, Runnable stderrPump) {
        Thread.ofVirtual().start(stdoutPump);
        Thread.ofVirtual().start(stderrPump);
    }

    void auditOpen(Principal caller, Asset asset, String clientContext, Instant openedAt) {
        String openDetail = AuditDetails.checked(
                clientContext == null || clientContext.isEmpty()
                        ? asset.auditDetail()
                        : asset.auditDetail() + " " + clientContext);
        unitOfWork.run(() -> audit.append(AuditEvent.of(
                caller.tenant(), caller.id(), OPEN_ACTION, AuditTargets.ASSET + asset.id(), openDetail, openedAt)));
    }

    void auditClose(Principal caller, Asset asset, long seconds, String outcome, boolean auditClose) {
        if (!auditClose) {
            return;
        }
        try {
            unitOfWork.run(() -> audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    CLOSE_ACTION,
                    AuditTargets.ASSET + asset.id(),
                    AuditDetails.of("durationSeconds", seconds, "outcome", outcome),
                    Instant.now())));
        } catch (RuntimeException e) {
            // The terminal is already closed; a failed close event must not keep the registry slot
            // or the map entry alive.
            log.error("cannot write terminal.close for asset {}", asset.id(), e);
        }
    }

    /** The handshake-captured client identity, already bounded and sanitized by the interceptor. */
    String clientContext(WebSocketSession session) {
        Object ip = session.getAttributes().get(CLIENT_IP_ATTRIBUTE);
        Object ua = session.getAttributes().get(USER_AGENT_ATTRIBUTE);
        if (ip == null && ua == null) {
            return "";
        }
        return AuditDetails.of(
                "clientIp", ip == null ? "unknown" : ip,
                "userAgent", ua == null ? "unknown" : ua);
    }

    void failStream(WebSocketSession outbound, String code, String message) {
        send(outbound, Map.of("type", "error", "code", code, "error", message == null ? "" : message));
    }

    private static String ticketOf(WebSocketSession session) {
        if (session.getUri() == null) {
            return null;
        }
        return UriComponentsBuilder.fromUri(session.getUri())
                .build()
                .getQueryParams()
                .getFirst("ticket");
    }

    void fail(WebSocketSession session, String code, String message) {
        send(session, Map.of("type", "error", "code", code, "error", message == null ? "" : message));
        try {
            session.close(CloseStatus.NORMAL);
        } catch (IOException bestEffortFailure) {
            // the socket is already gone

            System.getLogger(TerminalWebSocketHandler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    void send(WebSocketSession session, Map<String, ?> frame) {
        try {
            session.sendMessage(new TextMessage(mapper.writeValueAsString(frame)));
        } catch (IOException | RuntimeException bestEffortFailure) {
            // a failed send is a closed socket; the state's close path still runs from afterConnectionClosed

            System.getLogger(TerminalWebSocketHandler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
