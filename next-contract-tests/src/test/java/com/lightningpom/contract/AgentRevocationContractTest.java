package com.lightningpom.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.controlplane.ControlPlaneApplication;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.RevokeAgentUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.session.SessionPaths;
import java.net.URI;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What revocation has to mean when the machine is connected at the moment you revoke it.
 *
 * <p>A timestamp in a row is not a revocation: the agent has a live session that can still carry
 * frames, and the control plane has a session map that still knows it. This test drives the real
 * outbound websocket and checks all three consequences in order — the socket is closed, the key cannot
 * open another session, and a command is refused even if a caller tries anyway.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class AgentRevocationContractTest {

    private static final String DATABASE = "target/contract-revoke-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private RegisterAgentUseCase register;

    @Autowired
    private RevokeAgentUseCase revoke;

    @Autowired
    private DispatchCommandUseCase dispatch;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AuditRecorder audit;

    @Test
    void revokingAnOnlineAgentClosesItsSessionAndRefusesItsKeyAfterwards() throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        Principal owner = new Principal("operator", tenant, Set.of(Role.OWNER));
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        Instant now = Instant.now();
        String digest = "rv" + UUID.randomUUID().toString().replace("-", "");

        codes.save(new EnrollmentRecord(digest, tenant, "web-revoked", "operator", now.plusSeconds(300), null));
        AgentId agentId =
                register.register(digest, publicKey.toHex(), "1.0.0", now).orElseThrow();

        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        AgentSessionClient agent = new AgentSessionClient(
                endpoint, "web-revoked", publicKey, pair.getPrivate(), ExecRootFixture.enforcing());
        HelloAck ack = agent.connect(Duration.ofSeconds(15));
        assertEquals(agentId.toString(), ack.credentialId());

        AgentRecord revoked = revoke.revoke(owner, tenant, agentId, Instant.now());

        ExecutorService waiter = Executors.newSingleThreadExecutor(
                Thread.ofPlatform().name("revocation-waiter").factory());
        try {
            waiter.submit(agent::awaitSessionEnd).get(5, TimeUnit.SECONDS);
        } finally {
            waiter.shutdownNow();
        }

        agent.close();

        assertTrue(revoked.isRevoked(), "the returned row carries the revocation");
        assertTrue(agents.findById(tenant, agentId).orElseThrow().isRevoked());

        assertThrows(
                AgentUnreachableException.class,
                () -> dispatch.dispatch(
                        owner,
                        tenant,
                        agentId,
                        new CommandExecutionSpec(
                                "c-" + UUID.randomUUID(),
                                List.of("whoami"),
                                null,
                                null,
                                5_000,
                                Map.of(),
                                List.of(),
                                null),
                        Instant.now()));

        try (AgentSessionClient reconnect =
                new AgentSessionClient(endpoint, "web-revoked", publicKey, pair.getPrivate())) {
            IllegalStateException refusal =
                    assertThrows(IllegalStateException.class, () -> reconnect.connect(Duration.ofSeconds(10)));
            assertTrue(
                    (refusal + " / " + refusal.getCause()).contains("rejected"),
                    "expected the revoked key to be refused, got: " + refusal);
        }

        List<AuditChainEntry> chain = audit.chainAfter(tenant, 0, 50);
        assertTrue(
                chain.stream()
                        .anyMatch(entry ->
                                RevokeAgentUseCase.ACTION.equals(entry.event().action())),
                "revocation is an event with an author");
        assertTrue(AuditChain.firstViolation(chain).isEmpty(), "the chain still verifies");
    }

    @Test
    void anObserverCannotRevokeAnything() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        Principal observer = new Principal("viewer", tenant, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class,
                () -> revoke.revoke(observer, tenant, new AgentId(UUID.randomUUID()), Instant.now()));
    }
}
