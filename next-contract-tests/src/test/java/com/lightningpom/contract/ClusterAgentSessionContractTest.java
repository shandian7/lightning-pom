package com.lightningpom.contract;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.agent.session.AgentSessionRejectedException;
import com.lightningpom.controlplane.ControlPlaneApplication;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionRegistry.Route;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.RevokeAgentUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.session.SessionPaths;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Two real control-plane instances, one shared database and real agent sockets.
 *
 * <p>The standalone contract proves one handler can close the socket it holds. This slice proves the other
 * half: the instance that receives an operator's command, abort or revocation need not be the instance that
 * owns the agent connection. Commands travel through the encrypted task queue, aborts through the shared
 * inbox, and disconnects through the transactional outbox.
 */
@Tag("cluster-delivery")
class ClusterAgentSessionContractTest {

    private static final String OWNER_A = "cluster-owner-a";
    private static final String OWNER_B = "cluster-owner-b";
    private static final String TEST_CREDENTIAL_KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");
    private static final FrameCodec CODEC = new FrameCodec();

    @TempDir
    static Path work;

    private static ConfigurableApplicationContext ownerA;
    private static ConfigurableApplicationContext ownerB;
    private static int portA;
    private static int portB;

    @BeforeAll
    static void startTwoInstances() {
        Path database = work.resolve("cluster-agent-session.db");
        ownerA = startInstance(OWNER_A, database);
        try {
            ownerB = startInstance(OWNER_B, database);
        } catch (RuntimeException secondFailed) {
            ownerA.close();
            throw secondFailed;
        }
        portA = serverPort(ownerA);
        portB = serverPort(ownerB);
        assertEquals(OWNER_A, ownerA.getBean(AgentSessionRegistry.class).ownerInstanceId());
        assertEquals(OWNER_B, ownerB.getBean(AgentSessionRegistry.class).ownerInstanceId());
    }

    @AfterAll
    static void stopTwoInstances() {
        try {
            if (ownerB != null) {
                ownerB.close();
            }
        } finally {
            if (ownerA != null) {
                ownerA.close();
            }
        }
    }

    @Test
    void aCommandDispatchedByTheOtherInstanceRunsOnTheSocketOwner() {
        Identity identity = enroll("cluster-command");
        try (AgentSessionClient agent = connect(identity, portA)) {
            assertEquals(identity.id().toString(), agent.acknowledged().credentialId());
            Route route = ownerB.getBean(AgentSessionRegistry.class)
                    .findActive(identity.tenant(), identity.id(), Instant.now())
                    .orElseThrow();
            assertEquals(OWNER_A, route.ownerInstanceId());

            String commandId = "c-" + UUID.randomUUID();
            CommandResult result =
                    dispatch(ownerB, identity, spec(commandId, List.of(JAVA_BINARY, "-version"), 20_000));

            assertEquals(0, result.exitCode());
            assertTrue(result.stdoutBytes() + result.stderrBytes() > 0);
            List<AuditChainEntry> chain = ownerB.getBean(AuditRecorder.class).chainAfter(identity.tenant(), 0, 20);
            assertEquals(
                    List.of(RegisterAgentUseCase.ACTION, DispatchCommandUseCase.ACTION),
                    chain.stream().map(entry -> entry.event().action()).toList());
            assertTrue(AuditChain.firstViolation(chain).isEmpty());
        }
    }

    @Test
    void aRemoteAbortIsFiledAndDeliveredByTheSocketOwnersHeartbeat() throws Exception {
        Identity identity = enroll("cluster-abort");
        try (AgentSessionClient agent = connect(identity, portA)) {
            String commandId = "c-" + UUID.randomUUID();
            CommandExecutionSpec slow = spec(
                    commandId,
                    List.of(
                            JAVA_BINARY,
                            "-cp",
                            System.getProperty("java.class.path"),
                            SleepingCommand.class.getName(),
                            "30"),
                    120_000);
            // Dispatch blocks until the remote command finishes, so this test hands it to a pool thread; the
            // global test extension binds the permit on the test thread only, and a ScopedValue does not cross
            // a thread boundary. The named permit is how the background shape states that dependency, exactly
            // as the standalone counterpart does.
            CompletableFuture<CommandResult> running =
                    CompletableFuture.supplyAsync(() -> PermissionContext.legacyEntry(
                            "contract.clusterAgentSession.abortDispatch", () -> dispatch(ownerB, identity, slow)));
            await().atMost(Duration.ofSeconds(20))
                    .alias("the command starts on the socket owner")
                    .until(() -> agent.heartbeat(2_000L).runningCommands().contains(commandId));

            assertEquals(
                    CommandGateway.AbortOutcome.FILED,
                    ownerB.getBean(AbortCommandUseCase.class)
                            .abort(
                                    principal(identity),
                                    identity.tenant(),
                                    identity.id(),
                                    commandId,
                                    "remote operator",
                                    Instant.now()));
            assertTrue(ownerB.getBean(CommandAbortStore.class)
                    .find(identity.tenant(), commandId)
                    .isPresent());

            agent.heartbeat(3_000L);
            CommandResult result = running.get(60, TimeUnit.SECONDS);
            assertNull(result.exitCode(), "the remote abort was reported as a normal process exit");
            assertFalse(result.timedOut(), "an abort is not a timeout");
            assertTrue(ownerB.getBean(AuditRecorder.class).chainAfter(identity.tenant(), 0, 20).stream()
                    .anyMatch(entry -> entry.event().action().equals(AbortCommandUseCase.ACTION)
                            && entry.event().detail().contains("outcome=FILED")));
        }
    }

    @Test
    void revocationFromTheOtherInstanceClosesAnActiveSocketThroughTheOutbox() throws Exception {
        Identity identity = enroll("cluster-revoke-active");
        try (AgentSessionClient agent = connect(identity, portA)) {
            ownerB.getBean(RevokeAgentUseCase.class)
                    .revoke(principal(identity), identity.tenant(), identity.id(), Instant.now());

            CompletableFuture<Void> ended = CompletableFuture.runAsync(agent::awaitSessionEnd);
            ended.get(15, TimeUnit.SECONDS);
            assertTrue(ownerA.getBean(AgentStore.class)
                    .findById(identity.tenant(), identity.id())
                    .orElseThrow()
                    .isRevoked());
            await().atMost(Duration.ofSeconds(15))
                    .until(() -> routeState(ownerA, identity).equals("REVOKED"));
            await().atMost(Duration.ofSeconds(15)).until(() -> taskCount(ownerB, identity) == 0);
            assertThrows(
                    AgentUnreachableException.class,
                    () -> dispatch(
                            ownerB, identity, spec("c-" + UUID.randomUUID(), List.of(JAVA_BINARY, "-version"), 5_000)));
        }

        try (AgentSessionClient reconnect = new AgentSessionClient(
                endpoint(portA),
                identity.name(),
                identity.publicKey(),
                identity.pair().getPrivate())) {
            assertThrows(AgentSessionRejectedException.class, () -> reconnect.connect(Duration.ofSeconds(10)));
        }
    }

    @Test
    void revocationFromTheOtherInstanceClosesAPendingHandshakeThroughTheOutbox() throws Exception {
        Identity identity = enroll("cluster-revoke-pending");
        PendingHandshake pending = openPendingHandshake(identity);
        try {
            assertFalse(pending.challenge().sessionId().isBlank());
            assertEquals("PENDING", routeState(ownerA, identity));

            ownerB.getBean(RevokeAgentUseCase.class)
                    .revoke(principal(identity), identity.tenant(), identity.id(), Instant.now());

            pending.closed().get(15, TimeUnit.SECONDS);
            await().atMost(Duration.ofSeconds(15))
                    .until(() -> routeState(ownerA, identity).equals("REVOKED"));
            await().atMost(Duration.ofSeconds(15)).until(() -> taskCount(ownerB, identity) == 0);
        } finally {
            pending.socket().abort();
        }
    }

    @Test
    void aNewSocketGenerationFencesThePreviousOwner() throws Exception {
        Identity identity = enroll("cluster-takeover");
        try (AgentSessionClient first = connect(identity, portA)) {
            HelloAck firstAck = first.acknowledged();
            try (AgentSessionClient second = connect(identity, portB)) {
                HelloAck secondAck = second.acknowledged();
                assertNotEquals(firstAck.sessionId(), secondAck.sessionId());
                CompletableFuture<Void> firstEnded = CompletableFuture.runAsync(first::awaitSessionEnd);
                firstEnded.get(15, TimeUnit.SECONDS);

                Route route = ownerA.getBean(AgentSessionRegistry.class)
                        .findActive(identity.tenant(), identity.id(), Instant.now())
                        .orElseThrow();
                assertEquals(OWNER_B, route.ownerInstanceId());
                assertEquals(secondAck.sessionId(), route.sessionId());

                CommandResult result = dispatch(
                        ownerA, identity, spec("c-" + UUID.randomUUID(), List.of(JAVA_BINARY, "-version"), 20_000));
                assertEquals(0, result.exitCode(), "the old owner still accepted a fenced command");
            }
        }
    }

    private static ConfigurableApplicationContext startInstance(String instanceId, Path database) {
        return new SpringApplicationBuilder(ControlPlaneApplication.class)
                .profiles("cluster")
                .run(
                        "--server.port=0",
                        "--spring.datasource.url=jdbc:sqlite:" + database,
                        "--spring.datasource.driver-class-name=org.sqlite.JDBC",
                        "--spring.datasource.hikari.maximum-pool-size=1",
                        "--spring.datasource.hikari.connection-init-sql=PRAGMA journal_mode=WAL",
                        "--spring.datasource.hikari.data-source-properties.busy_timeout=10000",
                        "--spring.config.import=",
                        "--spring.cloud.nacos.config.enabled=false",
                        "--spring.cloud.nacos.discovery.enabled=false",
                        "--lightningpom.agent.cluster.instance-id=" + instanceId,
                        "--lightningpom.agent.cluster.task-scan-millis=50",
                        "--lightningpom.agent.cluster.task-claim-limit=8",
                        "--lightningpom.agent.cluster.task-workers=4",
                        "--lightningpom.asset.credential-key=" + TEST_CREDENTIAL_KEY,
                        "--lightningpom.security.bootstrap-admin-login=cluster_admin",
                        "--lightningpom.security.bootstrap-admin-password=cluster-operator-secret",
                        "--lightningpom.audit.anchoring=explicitly-disabled",
                        "--logging.level.root=WARN");
    }

    private static int serverPort(ConfigurableApplicationContext context) {
        return context.getEnvironment().getProperty("local.server.port", Integer.class);
    }

    private static Identity enroll(String name) {
        TenantId tenant = new TenantId(UUID.randomUUID());
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        Instant now = Instant.now();
        String digest = "cc" + UUID.randomUUID().toString().replace("-", "");
        ownerA.getBean(EnrollmentCodeStore.class)
                .save(new EnrollmentRecord(digest, tenant, name, "operator", now.plusSeconds(300), null));
        AgentId id = ownerA.getBean(RegisterAgentUseCase.class)
                .register(digest, publicKey.toHex(), "1.0.0", now)
                .orElseThrow();
        return new Identity(tenant, id, name, pair, publicKey);
    }

    private static AgentSessionClient connect(Identity identity, int port) {
        AgentSessionClient agent = new AgentSessionClient(
                endpoint(port),
                identity.name(),
                identity.publicKey(),
                identity.pair().getPrivate(),
                ExecRootFixture.enforcing());
        agent.connect(Duration.ofSeconds(15));
        return agent;
    }

    /** A root-less command: no directory was named, which is the shape a saved script sends. */
    private static CommandExecutionSpec spec(String commandId, List<String> argv, long timeoutMillis) {
        return new CommandExecutionSpec(commandId, argv, null, null, timeoutMillis, Map.of(), List.of(), null);
    }

    private static CommandResult dispatch(
            ConfigurableApplicationContext instance, Identity identity, CommandExecutionSpec spec) {
        return instance.getBean(DispatchCommandUseCase.class)
                .dispatch(principal(identity), identity.tenant(), identity.id(), spec, Instant.now());
    }

    private static Principal principal(Identity identity) {
        return new Principal("operator", identity.tenant(), Set.of(Role.OWNER));
    }

    private static URI endpoint(int port) {
        return URI.create("ws://127.0.0.1:" + port + SessionPaths.AGENT_SESSION);
    }

    private static String routeState(ConfigurableApplicationContext context, Identity identity) {
        return context.getBean(JdbcTemplate.class)
                .queryForObject(
                        "SELECT active_session_state FROM agent WHERE tenant_id = ? AND id = ?",
                        String.class,
                        identity.tenant().toString(),
                        identity.id().toString());
    }

    private static int taskCount(ConfigurableApplicationContext context, Identity identity) {
        return context.getBean(JdbcTemplate.class)
                .queryForObject(
                        "SELECT COUNT(*) FROM agent_session_task WHERE tenant_id = ? AND agent_id = ?",
                        Integer.class,
                        identity.tenant().toString(),
                        identity.id().toString());
    }

    private static PendingHandshake openPendingHandshake(Identity identity) throws Exception {
        PendingListener listener = new PendingListener();
        WebSocket socket = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(endpoint(portA), listener)
                .join();
        socket.sendText(
                        CODEC.encode(
                                ProtocolVersion.CURRENT,
                                MsgType.HELLO,
                                1,
                                Instant.now(),
                                new Hello(
                                        ProtocolVersion.CURRENT,
                                        identity.name(),
                                        identity.publicKey(),
                                        "1.0.0",
                                        List.of())),
                        true)
                .join();
        return new PendingHandshake(socket, listener.challenge.get(10, TimeUnit.SECONDS), listener.closed);
    }

    private record Identity(TenantId tenant, AgentId id, String name, KeyPair pair, OpaqueBytes publicKey) {}

    private record PendingHandshake(WebSocket socket, Challenge challenge, CompletableFuture<Void> closed) {}

    private static final class PendingListener implements WebSocket.Listener {
        private final CompletableFuture<Challenge> challenge = new CompletableFuture<>();
        private final CompletableFuture<Void> closed = new CompletableFuture<>();
        private final StringBuilder text = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            synchronized (text) {
                text.append(data);
                if (!last) {
                    webSocket.request(1);
                    return null;
                }
                String json = text.toString();
                text.setLength(0);
                try {
                    DecodedFrame frame = CODEC.decode(json);
                    if (frame.type() == MsgType.CHALLENGE) {
                        challenge.complete(CODEC.body(frame, Challenge.class));
                    }
                } catch (RuntimeException malformed) {
                    challenge.completeExceptionally(malformed);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            challenge.completeExceptionally(error);
            closed.completeExceptionally(error);
        }
    }
}
