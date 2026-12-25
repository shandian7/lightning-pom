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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.asset.core.terminal.TerminalTicket;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.core.terminal.TerminalToken;
import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStatusUnavailableException;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ExitCallback;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The terminal bridge with a real SSH server and a fake WebSocket: ticket consumption, SSH PTY, the
 * input/output frames, both audit events inside a unit of work, a close that races the handshake, and the
 * per-instance quota.
 */
class TerminalWebSocketHandlerTest {

    private static final Principal OWNER = new Principal("u-owner", TenantId.STANDALONE, Set.of(Role.OWNER));
    private static final String TOKEN = "ticket-token";
    private static final Duration IDLE = Duration.ofMinutes(10);
    private static final Duration MAX = Duration.ofHours(4);

    private Path directory;
    private SshServer server;
    private Asset asset;
    private DirectUnitOfWork unitOfWork;
    private RecordingAudit audit;
    private TenantStore tenants;

    /** Shells the SSH server handed out, in start order, so a test can wait for one to be destroyed. */
    private final List<EchoShell> shells = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startAnSshServer() throws IOException {
        directory = Files.createTempDirectory("lightningpom-terminal-ws");
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider(directory.resolve("hostkey.ser")));
        server.setPasswordAuthenticator((username, password, session) -> "secret".equals(password));
        server.setShellFactory(channel -> {
            EchoShell shell = new EchoShell();
            shells.add(shell);
            return shell;
        });
        server.start();
        Instant at = Instant.parse("2026-11-09T12:00:00Z");
        asset = new Asset(
                UUID.randomUUID(),
                TenantId.STANDALONE,
                "terminal",
                "127.0.0.1",
                server.getPort(),
                "probe-user",
                AssetAuthType.PASSWORD,
                new SealedSecret("sealed", 1),
                null,
                null,
                at,
                "tester",
                at,
                "tester");
        unitOfWork = new DirectUnitOfWork();
        audit = new RecordingAudit(unitOfWork);
        tenants = mock(TenantStore.class, Mockito.CALLS_REAL_METHODS);
        when(tenants.statusOf(TenantId.STANDALONE)).thenReturn(TenantStatus.ACTIVE);
    }

    @AfterEach
    void stopTheServer() throws IOException {
        if (server != null) {
            server.stop(true);
        }
    }

    @Test
    void aTicketOpensAShellAndBothAuditEventsAreInsideTransactions() throws Exception {
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "session-1");
        TerminalWebSocketHandler handler =
                handler(TOKEN, OWNER.id(), asset.id(), new TerminalRegistry(2, 8), passwordCipher());

        handler.afterConnectionEstablished(session);
        await(() -> frames.stream().anyMatch(frame -> frame.contains("\"ready\"")), "no ready frame: " + frames);

        await(() -> frames.stream().anyMatch(frame -> frame.contains("shell-ready")), "no output frame: " + frames);
        handler.handleTextMessage(session, new TextMessage("{\"type\":\"input\",\"data\":\"echo ws-hello\\n\"}"));

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        await(
                () -> audit.events.stream().anyMatch(e -> e.action().equals("terminal.close")),
                "no close event: " + audit.events);

        int open = indexOf("terminal.open");
        int close = indexOf("terminal.close");
        assertTrue(open >= 0, audit.events.toString());
        assertTrue(close > open, audit.events.toString());
        assertTrue(audit.inTransaction.get(open), "terminal.open must be written inside a unit of work");
        assertTrue(audit.inTransaction.get(close), "terminal.close must be written inside a unit of work");
        String detail = audit.events.get(close).detail();
        assertTrue(detail.contains("durationSeconds="), detail);
        assertTrue(detail.contains("outcome="), detail);
        assertFalse(detail.contains("ws-hello"), "the audit detail must not carry terminal content: " + detail);
    }

    @Test
    void aCloseBeforeTheHandshakeFinishesLeavesNoOrphanOpen() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AssetSecretCipher blocking = new AssetSecretCipher() {
            @Override
            public SealedSecret seal(AssetCredentials credentials) {
                return new SealedSecret("sealed", 1);
            }

            @Override
            public AssetCredentials open(SealedSecret sealed) {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException _) {
                    Thread.currentThread().interrupt();
                }
                return AssetCredentials.password("secret");
            }
        };
        TerminalRegistry registry = new TerminalRegistry(2, 8);
        TerminalWebSocketHandler handler = handler(TOKEN, OWNER.id(), asset.id(), registry, blocking);
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "race-1");

        handler.afterConnectionEstablished(session);
        assertTrue(entered.await(5, TimeUnit.SECONDS), "the connect thread never reached the cipher");
        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        release.countDown();

        // The connect thread is past the cipher and is about to decide what to do with the SSH shell it is
        // acquiring. Waiting for that shell to be destroyed is the observable end of the open path: reading
        // the audit after it cannot miss an open event the losing side would have appended.
        await(
                () -> !shells.isEmpty() && shells.getLast().stopped.getCount() == 0,
                "the handshake's SSH shell was never closed");

        assertTrue(
                audit.events.stream().noneMatch(e -> e.action().equals("terminal.open")),
                "a session that closed during the handshake must not leave an open event: " + audit.events);
        assertTrue(registry.hasRoom(TenantId.STANDALONE, OWNER.id()), "the slot must be free again after the close");
    }

    @Test
    void aFullInstanceRefusesASecondSessionWithTheLimitFrame() throws Exception {
        TerminalRegistry registry = new TerminalRegistry(1, 8);
        TerminalWebSocketHandler handler = handler(TOKEN, OWNER.id(), asset.id(), registry, passwordCipher());
        List<String> firstFrames = new CopyOnWriteArrayList<>();
        WebSocketSession first = session(firstFrames, TOKEN, "session-1");
        handler.afterConnectionEstablished(first);
        await(() -> firstFrames.stream().anyMatch(frame -> frame.contains("\"ready\"")), "no ready frame");

        List<String> secondFrames = new CopyOnWriteArrayList<>();
        WebSocketSession second = session(secondFrames, TOKEN, "session-2");
        handler.afterConnectionEstablished(second);
        await(
                () -> secondFrames.stream().anyMatch(frame -> frame.contains("TERMINAL_LIMIT")),
                "no limit frame: " + secondFrames);

        handler.afterConnectionClosed(first, CloseStatus.NORMAL);
        await(() -> audit.events.stream().anyMatch(e -> e.action().equals("terminal.close")), "no close event");
    }

    @Test
    void closeAllClosesThatAssetsSessionsWithTheReason() throws Exception {
        TerminalRegistry registry = new TerminalRegistry(2, 8);
        TerminalWebSocketHandler handler = handler(TOKEN, OWNER.id(), asset.id(), registry, passwordCipher());
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "session-1");
        handler.afterConnectionEstablished(session);
        await(() -> frames.stream().anyMatch(frame -> frame.contains("\"ready\"")), "no ready frame");

        handler.closeAll(TenantId.STANDALONE, asset.id(), "assetDeleted");

        await(() -> audit.events.stream().anyMatch(e -> e.action().equals("terminal.close")), "no close event");
        String detail = audit.events.stream()
                .filter(e -> e.action().equals("terminal.close"))
                .findFirst()
                .orElseThrow()
                .detail();
        assertTrue(detail.contains("outcome=assetDeleted"), detail);
        assertTrue(registry.hasRoom(TenantId.STANDALONE, OWNER.id()));
    }

    @Test
    void closeTenantClosesEverySessionForThatTenant() throws Exception {
        TerminalRegistry registry = new TerminalRegistry(2, 8);
        TerminalWebSocketHandler handler = handler(TOKEN, OWNER.id(), asset.id(), registry, passwordCipher());
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "session-1");
        handler.afterConnectionEstablished(session);
        await(() -> frames.stream().anyMatch(frame -> frame.contains("\"ready\"")), "no ready frame");

        handler.closeTenant(TenantId.STANDALONE, "tenant_suspended");

        await(() -> frames.stream().anyMatch(frame -> frame.contains("tenant_suspended")), "no tenant exit frame");
        await(() -> audit.events.stream().anyMatch(e -> e.action().equals("terminal.close")), "no close event");
        String detail = audit.events.stream()
                .filter(e -> e.action().equals("terminal.close"))
                .findFirst()
                .orElseThrow()
                .detail();
        assertTrue(detail.contains("outcome=tenant_suspended"), detail);
        assertTrue(registry.hasRoom(TenantId.STANDALONE, OWNER.id()));
    }

    @Test
    void aSuspendedTenantRefusesANewTerminalHandshake() throws Exception {
        when(tenants.statusOf(TenantId.STANDALONE)).thenReturn(TenantStatus.SUSPENDED);
        TerminalRegistry registry = new TerminalRegistry(2, 8);
        TerminalWebSocketHandler handler = handler(TOKEN, OWNER.id(), asset.id(), registry, passwordCipher());
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "session-1");

        handler.afterConnectionEstablished(session);

        await(() -> frames.stream().anyMatch(frame -> frame.contains("TENANT_SUSPENDED")), "no suspension frame");
        assertTrue(registry.hasRoom(TenantId.STANDALONE, OWNER.id()));
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void anOpenTerminalNoticesATenantSuspension() throws Exception {
        TerminalRegistry registry = new TerminalRegistry(2, 8);
        TerminalWebSocketHandler handler = handler(TOKEN, OWNER.id(), asset.id(), registry, passwordCipher());
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "session-1");
        handler.afterConnectionEstablished(session);
        await(() -> frames.stream().anyMatch(frame -> frame.contains("\"ready\"")), "no ready frame");
        when(tenants.statusOf(TenantId.STANDALONE)).thenReturn(TenantStatus.SUSPENDED);

        await(() -> frames.stream().anyMatch(frame -> frame.contains("tenant_suspended")), "no tenant exit frame");
        await(() -> audit.events.stream().anyMatch(e -> e.action().equals("terminal.close")), "no close event");
        assertTrue(registry.hasRoom(TenantId.STANDALONE, OWNER.id()));
    }

    @Test
    void aTransientStatusReadFailureDoesNotCloseAnOpenTerminal() throws Exception {
        TerminalRegistry registry = new TerminalRegistry(1, 8);
        TerminalWebSocketHandler handler = handler(TOKEN, OWNER.id(), asset.id(), registry, passwordCipher());
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "session-1");
        handler.afterConnectionEstablished(session);
        await(() -> frames.stream().anyMatch(frame -> frame.contains("\"ready\"")), "no ready frame");
        when(tenants.statusOf(TenantId.STANDALONE))
                .thenThrow(new TenantStatusUnavailableException("offline", new IllegalStateException("offline")));

        Awaitility.await()
                .during(Duration.ofMillis(1200))
                .atMost(Duration.ofSeconds(3))
                .until(() -> frames.stream().noneMatch(frame -> frame.contains("tenant_suspended")));

        assertTrue(audit.events.stream().noneMatch(e -> e.action().equals("terminal.close")));
        assertFalse(registry.hasRoom(TenantId.STANDALONE, OWNER.id()));
        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
    }

    @Test
    void aTicketForAnotherAssetIsRefused() throws Exception {
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "session-1");
        TerminalWebSocketHandler handler =
                handler(TOKEN, OWNER.id(), UUID.randomUUID(), new TerminalRegistry(2, 8), passwordCipher());

        handler.afterConnectionEstablished(session);

        await(
                () -> frames.stream().anyMatch(frame -> frame.contains("TERMINAL_TICKET_EXPIRED")),
                "no error frame: " + frames);
        assertTrue(audit.events.isEmpty(), "a refused ticket is not an audit event: " + audit.events);
    }

    @Test
    void anUnknownTicketIsRefusedWithTheTicketCode() throws Exception {
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, "wrong-token", "session-1");
        TerminalWebSocketHandler handler =
                handler(TOKEN, OWNER.id(), asset.id(), new TerminalRegistry(2, 8), passwordCipher());

        handler.afterConnectionEstablished(session);

        await(
                () -> frames.stream().anyMatch(frame -> frame.contains("TERMINAL_TICKET_EXPIRED")),
                "no error frame: " + frames);
    }

    @Test
    void aTicketForAnotherAccountIsRefused() throws Exception {
        List<String> frames = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(frames, TOKEN, "session-1");
        TerminalWebSocketHandler handler =
                handler(TOKEN, "somebody-else", asset.id(), new TerminalRegistry(2, 8), passwordCipher());

        handler.afterConnectionEstablished(session);

        await(
                () -> frames.stream().anyMatch(frame -> frame.contains("TERMINAL_TICKET_EXPIRED")),
                "no error frame: " + frames);
    }

    private TerminalWebSocketHandler handler(
            String ticketToken,
            String ticketUser,
            UUID ticketAsset,
            TerminalRegistry registry,
            AssetSecretCipher cipher) {
        SessionRegistry sessions = Mockito.mock(SessionRegistry.class);
        when(sessions.isLive(any())).thenReturn(true);
        return new TerminalWebSocketHandler(
                assetStore(),
                cipher,
                tickets(ticketToken, ticketUser, ticketAsset),
                registry,
                audit,
                unitOfWork,
                sessions,
                tenants,
                IDLE,
                MAX);
    }

    private AssetStore assetStore() {
        return new AssetStore() {
            @Override
            public PageResult<Asset> page(
                    TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
                String needle = query == null ? null : query.toLowerCase();
                return PageSlices.of(
                        list(tenant),
                        a -> scope.allows(a.id(), null, callerId)
                                && (needle == null || a.name().toLowerCase().contains(needle)),
                        request);
            }

            /** Not a port method: this is the double's own list, the one {@link #page} slices. */
            public List<Asset> list(TenantId tenant) {
                return List.of(asset);
            }

            @Override
            public Optional<Asset> find(TenantId tenant, UUID id) {
                return asset.id().equals(id) ? Optional.of(asset) : Optional.empty();
            }

            @Override
            public void create(Asset value) {}

            @Override
            public boolean update(Asset value, Instant expectedUpdatedAt) {
                return true;
            }

            @Override
            public boolean delete(TenantId tenant, UUID id) {
                return false;
            }
        };
    }

    private static AssetSecretCipher passwordCipher() {
        return new AssetSecretCipher() {
            @Override
            public SealedSecret seal(AssetCredentials credentials) {
                return new SealedSecret("sealed", 1);
            }

            @Override
            public AssetCredentials open(SealedSecret sealed) {
                return AssetCredentials.password("secret");
            }
        };
    }

    private static TerminalTicketStore tickets(String token, String user, UUID ticketAsset) {
        return new TerminalTicketStore() {
            @Override
            public void create(TerminalTicket ticket) {}

            @Override
            public Optional<TerminalTicket> consume(String tokenDigest, Instant now) {
                if (!TerminalToken.digest(token).equals(tokenDigest)) {
                    return Optional.empty();
                }
                return Optional.of(new TerminalTicket(
                        tokenDigest, TenantId.STANDALONE, user, ticketAsset, now.plusSeconds(30), now));
            }
        };
    }

    private WebSocketSession session(List<String> frames, String token, String id) throws IOException {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        attributes.put(TerminalWebSocketHandler.PRINCIPAL_ATTRIBUTE, OWNER);
        attributes.put(TerminalWebSocketHandler.ASSET_ATTRIBUTE, asset.id());
        when(session.getId()).thenReturn(id);
        when(session.getAttributes()).thenReturn(attributes);
        when(session.getUri()).thenReturn(URI.create("/api/v1/assets/" + asset.id() + "/terminal?ticket=" + token));
        when(session.isOpen()).thenReturn(true);
        doAnswer(invocation -> {
                    frames.add(((TextMessage) invocation.getArgument(0)).getPayload());
                    return null;
                })
                .when(session)
                .sendMessage(any());
        return session;
    }

    private int indexOf(String action) {
        for (int i = 0; i < audit.events.size(); i++) {
            if (audit.events.get(i).action().equals(action)) {
                return i;
            }
        }
        return -1;
    }

    /** Waits for a handler thread to make a condition true, naming the expectation when it does not. */
    private static void await(BooleanSupplier condition, String message) {
        // Qualified so this helper's own name does not hide the imported one.
        Awaitility.await().atMost(Duration.ofSeconds(10)).alias(message).until(condition::getAsBoolean);
    }

    /** A shell that announces itself and stays alive until the channel is closed. */
    private static final class EchoShell implements Command {

        private OutputStream output;
        private ExitCallback callback;
        private final CountDownLatch stopped = new CountDownLatch(1);

        @Override
        public void setInputStream(InputStream input) {}

        @Override
        public void setOutputStream(OutputStream output) {
            this.output = output;
        }

        @Override
        public void setErrorStream(OutputStream errorStream) {}

        @Override
        public void setExitCallback(ExitCallback callback) {
            this.callback = callback;
        }

        @Override
        public void start(ChannelSession channel, Environment environment) {
            try {
                output.write("shell-ready\n".getBytes(StandardCharsets.UTF_8));
                output.flush();
            } catch (IOException _) {
                // the channel was already gone
            }
            Thread.ofVirtual().start(() -> {
                try {
                    stopped.await();
                } catch (InterruptedException _) {
                    Thread.currentThread().interrupt();
                }
                callback.onExit(0);
            });
        }

        @Override
        public void destroy(ChannelSession channel) {
            stopped.countDown();
        }
    }

    private static final class DirectUnitOfWork implements UnitOfWork {

        private final AtomicInteger depth = new AtomicInteger();

        @Override
        public <T> T run(Supplier<T> work) {
            depth.incrementAndGet();
            try {
                return work.get();
            } finally {
                depth.decrementAndGet();
            }
        }

        private int depth() {
            return depth.get();
        }
    }

    private static final class RecordingAudit implements AuditRecorder {

        private final List<AuditEvent> events = new CopyOnWriteArrayList<>();
        private final List<Boolean> inTransaction = new CopyOnWriteArrayList<>();
        private final DirectUnitOfWork unitOfWork;

        private RecordingAudit(DirectUnitOfWork unitOfWork) {
            this.unitOfWork = unitOfWork;
        }

        @Override
        public void append(AuditEvent event) {
            events.add(event);
            inTransaction.add(unitOfWork.depth() > 0);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
