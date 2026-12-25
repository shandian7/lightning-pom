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

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.asset.AssetUnreachableException;
import com.lightningpom.asset.core.asset.HostKeyChangedException;
import com.lightningpom.asset.core.asset.InvalidKeyMaterialException;
import com.lightningpom.asset.core.asset.SshAuthFailedException;
import com.lightningpom.asset.core.terminal.TerminalTicket;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.core.terminal.TerminalToken;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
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
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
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
 * <p>The open/close path is one state machine under one lock: a WebSocket that closes while the SSH
 * connect is still in flight leaves no {@code terminal.open} without a matching close and no live PTY.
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
    private final Map<String, TerminalState> states = new ConcurrentHashMap<>();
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
        TerminalState state = new TerminalState(
                caller, found.get(), session, outbound, consumed.get().sessionDigest());
        states.put(session.getId(), state);
        sessionsByTenant
                .computeIfAbsent(caller.tenant(), ignored -> ConcurrentHashMap.newKeySet())
                .add(session.getId());
        // The tenant may have been suspended between the first status read and registry acquisition.
        if (tenants.statusOf(caller.tenant()) == TenantStatus.SUSPENDED) {
            state.fail("TENANT_SUSPENDED", "this tenant is suspended");
            return;
        }
        state.start();
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        TerminalState state = states.get(session.getId());
        if (state == null || state.closed) {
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
        TerminalState state = states.get(session.getId());
        if (state != null) {
            state.close("closed");
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        TerminalState state = states.get(session.getId());
        if (state != null) {
            state.close("closed");
        }
    }

    @Override
    public void closeAll(TenantId tenant, UUID assetId, String reason) {
        for (String sessionId : sessionsByTenant.getOrDefault(tenant, Set.of())) {
            TerminalState state = states.get(sessionId);
            if (state != null && state.asset.id().equals(assetId)) {
                state.close(reason);
            }
        }
    }

    @Override
    public void closeTenant(TenantId tenant, String reason) {
        for (String sessionId : sessionsByTenant.getOrDefault(tenant, Set.of())) {
            TerminalState state = states.get(sessionId);
            if (state != null) {
                send(state.outbound, Map.of("type", "exit", "code", -1, "reason", reason));
                state.close(reason);
            }
        }
    }

    private boolean isTenantSuspended(TenantId tenant) {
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

    private static String ticketOf(WebSocketSession session) {
        if (session.getUri() == null) {
            return null;
        }
        return UriComponentsBuilder.fromUri(session.getUri())
                .build()
                .getQueryParams()
                .getFirst("ticket");
    }

    /** The handshake-captured client identity, already bounded and sanitized by the interceptor. */
    private static String clientContext(WebSocketSession session) {
        Object ip = session.getAttributes().get(CLIENT_IP_ATTRIBUTE);
        Object ua = session.getAttributes().get(USER_AGENT_ATTRIBUTE);
        if (ip == null && ua == null) {
            return "";
        }
        return AuditDetails.of(
                "clientIp", ip == null ? "unknown" : ip,
                "userAgent", ua == null ? "unknown" : ua);
    }

    private void fail(WebSocketSession session, String code, String message) {
        send(session, Map.of("type", "error", "code", code, "error", message == null ? "" : message));
        try {
            session.close(CloseStatus.NORMAL);
        } catch (IOException bestEffortFailure) {
            // the socket is already gone

            System.getLogger(TerminalWebSocketHandler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private void send(WebSocketSession session, Map<String, ?> frame) {
        try {
            session.sendMessage(new TextMessage(mapper.writeValueAsString(frame)));
        } catch (IOException | RuntimeException bestEffortFailure) {
            // a failed send is a closed socket; the state's close path still runs from afterConnectionClosed

            System.getLogger(TerminalWebSocketHandler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private final class TerminalState {

        private final Principal caller;
        private final Asset asset;
        private final WebSocketSession session;
        private final WebSocketSession outbound;
        /** The session that asked for the ticket, or null for a ticket issued before V40. */
        private final String sessionDigest;

        private final AtomicLong lastActivity = new AtomicLong(System.nanoTime());
        // The open audit runs inside this lock and may sleep in RetryingUnitOfWork's backoff; a monitor
        // would pin this virtual thread's carrier (JDK 21), so the state machine parks on a ReentrantLock.
        private final ReentrantLock lock = new ReentrantLock();
        private TerminalSession terminal;
        private Instant openedAt;
        private volatile boolean closed;
        private boolean openAudited;
        private boolean released;

        private TerminalState(
                Principal caller,
                Asset asset,
                WebSocketSession session,
                WebSocketSession outbound,
                String sessionDigest) {
            this.caller = caller;
            this.asset = asset;
            this.session = session;
            this.outbound = outbound;
            this.sessionDigest = sessionDigest;
        }

        private void start() {
            Thread.ofVirtual().name("terminal-" + session.getId()).start(this::run);
        }

        private void touch() {
            lastActivity.set(System.nanoTime());
        }

        private void run() {
            try {
                if (!openSession()) {
                    return;
                }
                while (!closed) {
                    if (stopIfDone()) {
                        return;
                    }
                }
            } catch (AssetNotFoundException e) {
                fail("NOT_FOUND", e.getMessage());
            } catch (AssetUnreachableException e) {
                fail("ASSET_UNREACHABLE", e.getMessage());
            } catch (SshAuthFailedException e) {
                fail("SSH_AUTH_FAILED", e.getMessage());
            } catch (HostKeyChangedException e) {
                fail("HOST_KEY_CHANGED", e.getMessage());
            } catch (InvalidKeyMaterialException e) {
                fail("INVALID_REQUEST", e.getMessage());
            } catch (RuntimeException e) {
                fail("ASSET_UNREACHABLE", "the terminal session failed");
            } finally {
                close("closed");
            }
        }

        /** Opens the SSH terminal, registers the audit event and starts the output pumps; false if already closed. */
        private boolean openSession() {
            AssetCredentials credentials = cipher.open(asset.secret());
            TerminalSession opened = TerminalSession.open(asset, credentials, 80, 24);
            lock.lock();
            try {
                if (closed) {
                    // The WebSocket went away while the SSH handshake was in flight: close the PTY we
                    // just acquired and leave no open event behind. The close path already released the
                    // registry slot.
                    opened.close();
                    return false;
                }
                terminal = opened;
                openedAt = Instant.now();
                // Inside the lock so a close cannot slip between the open event and the flag that tells
                // close() there is something to close. Moving the append out would let a concurrent close
                // sequence its terminal.close before this terminal.open lands in the chain.
                Instant openedAtSnapshot = openedAt;
                String clientContext = clientContext(session);
                String openDetail = AuditDetails.checked(
                        clientContext.isEmpty() ? asset.auditDetail() : asset.auditDetail() + " " + clientContext);
                unitOfWork.run(() -> audit.append(AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        OPEN_ACTION,
                        AuditTargets.ASSET + asset.id(),
                        openDetail,
                        openedAtSnapshot)));
                openAudited = true;
            } finally {
                lock.unlock();
            }
            send(outbound, Map.of("type", "ready"));
            Thread.ofVirtual().start(() -> pump(terminal.output()));
            Thread.ofVirtual().start(() -> pump(terminal.errors()));
            return true;
        }

        /** Checks the terminal process, revoked session, suspended tenant and idle/max deadlines; exits when one fires. */
        private boolean stopIfDone() {
            if (terminal.waitForClose(Duration.ofSeconds(1))) {
                exitWith(terminal.exitCode(), "exit");
                return true;
            }
            // One indexed read a second, the same cost the request path pays per call. It is the only
            // thing that notices an eviction on this channel: the socket presents a ticket, not a cookie,
            // so without it a revoked operator kept a shell for the four-hour maximum.
            if (sessionDigest != null && !sessions.isLive(sessionDigest)) {
                exitWith(-1, "revoked");
                return true;
            }
            if (isTenantSuspended(caller.tenant())) {
                exitWith(-1, "tenant_suspended");
                return true;
            }
            Duration idle = Duration.ofNanos(System.nanoTime() - lastActivity.get());
            if (idle.compareTo(idleTimeout) > 0
                    || Duration.between(openedAt, Instant.now()).compareTo(maxDuration) > 0) {
                exitWith(-1, "timeout");
                return true;
            }
            return false;
        }

        private void exitWith(Integer exitCode, String reason) {
            send(outbound, Map.of("type", "exit", "code", exitCode == null ? -1 : exitCode, "reason", reason));
            close(reason);
        }

        private void pump(InputStream stream) {
            byte[] buffer = new byte[8192];
            IncrementalUtf8 decoder = new IncrementalUtf8();
            try (stream) {
                int read;
                while ((read = stream.read(buffer)) > 0) {
                    String text = decoder.decode(buffer, read);
                    if (!text.isEmpty()) {
                        send(outbound, Map.of("type", "output", "data", text));
                    }
                }
                String rest = decoder.flush();
                if (!rest.isEmpty()) {
                    send(outbound, Map.of("type", "output", "data", rest));
                }
            } catch (IOException bestEffortFailure) {
                // the channel closed underneath the reader; the wait loop reports the exit

                System.getLogger(TerminalWebSocketHandler.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        }

        private void write(String data) {
            TerminalSession open = terminal;
            if (open == null) {
                return;
            }
            try {
                OutputStream input = open.input();
                input.write(data.getBytes(StandardCharsets.UTF_8));
                input.flush();
            } catch (IOException _) {
                fail("ASSET_UNREACHABLE", "the SSH channel is gone");
            }
        }

        private void resize(int columns, int rows) {
            TerminalSession open = terminal;
            if (open == null) {
                return;
            }
            try {
                open.resize(columns, rows);
            } catch (IOException _) {
                fail("ASSET_UNREACHABLE", "the SSH channel is gone");
            }
        }

        private void fail(String code, String message) {
            send(outbound, Map.of("type", "error", "code", code, "error", message == null ? "" : message));
            close("closed");
        }

        private void close(String reason) {
            TerminalSession toClose;
            boolean auditClose;
            Instant opened;
            String outcome;
            lock.lock();
            try {
                if (closed) {
                    return;
                }
                closed = true;
                outcome = reason;
                toClose = terminal;
                auditClose = openAudited;
                opened = openedAt;
            } finally {
                lock.unlock();
            }
            try {
                if (toClose != null) {
                    toClose.close();
                }
            } finally {
                try {
                    if (auditClose) {
                        long seconds = opened == null
                                ? 0
                                : Math.max(
                                        0,
                                        Duration.between(opened, Instant.now()).toSeconds());
                        unitOfWork.run(() -> audit.append(AuditEvent.of(
                                caller.tenant(),
                                caller.id(),
                                CLOSE_ACTION,
                                AuditTargets.ASSET + asset.id(),
                                AuditDetails.of("durationSeconds", seconds, "outcome", outcome),
                                Instant.now())));
                    }
                } catch (RuntimeException e) {
                    // The terminal is already closed; a failed close event must not keep the registry slot
                    // or the map entry alive.
                    log.error("cannot write terminal.close for asset {}", asset.id(), e);
                } finally {
                    if (!released) {
                        registry.release(caller.tenant(), caller.id());
                        released = true;
                    }
                    states.remove(session.getId(), this);
                    Set<String> tenantSessions = sessionsByTenant.get(caller.tenant());
                    if (tenantSessions != null) {
                        tenantSessions.remove(session.getId());
                        if (tenantSessions.isEmpty()) {
                            sessionsByTenant.remove(caller.tenant(), tenantSessions);
                        }
                    }
                    try {
                        if (outbound.isOpen()) {
                            outbound.close(CloseStatus.NORMAL);
                        }
                    } catch (IOException bestEffortFailure) {
                        // already closed

                        System.getLogger(TerminalWebSocketHandler.class.getName())
                                .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                    }
                }
            }
        }
    }
}
