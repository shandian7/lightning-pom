package com.lightningpom.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.controlplane.ControlPlaneApplication;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.CreateTenantUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.SelectTenantUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.CommandDispatch;
import com.lightningpom.protocol.CommandResult;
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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A machine enrolled in the <em>second</em> tenant, and the isolation that only exists once there is a second
 * tenant to be isolated from.
 *
 * <p>{@code TenantApiTest} proves the fleet list follows the session. This proves the harder half: the whole
 * outbound handshake — enrollment code, Ed25519 challenge, a real process run over the live session — works
 * against a tenant that was not the deployment's first, and an operator standing in the first tenant cannot
 * reach that machine. Every tenant-scoped claim made elsewhere in this repository was, until here, tested with
 * exactly one tenant in play; a scoping bug that reads "the only tenant" would have looked correct forever.
 *
 * <p>Enrollment goes through {@code CreateTenantUseCase} and the principal through
 * {@code SelectTenantUseCase} rather than hand-built objects, so the fixture is exercised by the same code the
 * HTTP layer calls.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class MultiTenantAgentSessionContractTest {

    private static final String DATABASE = "target/contract-tenants-" + UUID.randomUUID() + ".db";
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private CreateTenantUseCase createTenant;

    @Autowired
    private SelectTenantUseCase selectTenant;

    @Autowired
    private UserStore users;

    @Autowired
    private TenantStore tenants;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private RegisterAgentUseCase register;

    @Autowired
    private DispatchCommandUseCase dispatch;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AuditRecorder audit;

    @Test
    void aMachineEnrolledInTheSecondTenantServesOnlyThatTenant() {
        Principal home = founder("multi-founder");
        TenantId abroad = createTenant.create(home, "plant edge", Instant.now());
        Principal inside = selectTenant.select(home, abroad, Instant.now());

        assertEquals(Set.of(Role.OWNER), inside.roles());
        assertEquals("plant edge", tenants.displayNameOf(abroad).orElseThrow());

        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        Instant now = Instant.now();
        String digest = "mt" + UUID.randomUUID().toString().replace("-", "");
        codes.save(new EnrollmentRecord(digest, abroad, "edge-abroad", "founder", now.plusSeconds(300), null));
        AgentId agentId = register.register(digest, publicKey.toHex(), "1.0.0", now)
                .orElseThrow(() -> new AssertionError("enrollment into the second tenant was refused"));

        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        try (AgentSessionClient agent = new AgentSessionClient(endpoint, "edge-abroad", publicKey, pair.getPrivate())) {
            HelloAck ack = agent.connect(Duration.ofSeconds(15));
            assertEquals(
                    agentId.toString(),
                    ack.credentialId(),
                    "the session resolves through the global key lookup and lands in the tenant that enrolled it");

            CommandResult result = dispatch.dispatch(
                    inside,
                    abroad,
                    agentId,
                    new CommandDispatch(
                            "c-" + UUID.randomUUID(), List.of(JAVA_BINARY, "-version"), null, 20_000, Map.of()),
                    Instant.now());
            assertEquals(0, result.exitCode(), "the machine runs for its own tenant");
        }

        // The same operator, back in the tenant they started in, cannot point at that machine — and the answer
        // is the deliberate "this tenant has no such agent" 503 shape rather than a 404 that would confirm the
        // id exists somewhere else.
        AgentUnreachableException refused = assertThrows(
                AgentUnreachableException.class,
                () -> dispatch.dispatch(
                        home,
                        TenantId.STANDALONE,
                        agentId,
                        new CommandDispatch(
                                "c-" + UUID.randomUUID(), List.of(JAVA_BINARY, "-version"), null, 20_000, Map.of()),
                        Instant.now()));
        assertTrue(refused.getMessage().contains("for this tenant"), refused.getMessage());
        assertFalse(
                agents.findById(TenantId.STANDALONE, agentId).isPresent(),
                "the row is not readable through the other tenant's store either");

        List<String> abroadChain = actions(abroad);
        assertEquals(
                List.of(
                        CreateTenantUseCase.ACTION,
                        SelectTenantUseCase.ACTION,
                        RegisterAgentUseCase.ACTION,
                        DispatchCommandUseCase.ACTION),
                abroadChain,
                "one tenant's history reads in order on its own chain: founded, entered, a machine enrolled "
                        + "into it, a command run on that machine");
        assertTrue(
                actions(TenantId.STANDALONE).isEmpty(),
                "and none of that was written into the tenant the founder came from");
    }

    /**
     * A real account, because {@code CreateTenantUseCase} takes the founder's membership from the caller's id
     * and an id that is not a person would make the fixture lie about the shape it is testing.
     */
    private Principal founder(String login) {
        UUID id = UUID.randomUUID();
        users.save(
                UserAccount.local(id, login, login, hasher.hash("long-enough-secret".toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                Instant.now());
        return new Principal(id.toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
    }

    private List<String> actions(TenantId tenant) {
        return audit.chainAfter(tenant, 0, 50).stream()
                .map(AuditChainEntry::event)
                .map(event -> event.action())
                .toList();
    }
}
