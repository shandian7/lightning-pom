package com.lightningpom.contract;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.lightningpom.agent.AgentDaemon;
import com.lightningpom.agent.AgentSettings;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.controlplane.ControlPlaneApplication;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.protocol.CommandExecutionSpec;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Proves the shipped entry point does what the entry point is for: after its session is lost, the
 * daemon comes back on its own and is still the same agent.
 *
 * <p>The displacement uses the real key on purpose. Two sessions presenting one key are the same
 * agent, and the control plane keeps the newest; this is a failover test, not an attack test.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class AgentDaemonReconnectTest {

    private static final String DATABASE = "target/daemon-" + UUID.randomUUID() + ".db";
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
        // Short enough that a test can watch a beat land; the agent takes its interval from HELLO_ACK.
        registry.add("lightningpom.agent.heartbeat-interval-millis", () -> "200");
    }

    @LocalServerPort
    private int port;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private RegisterAgentUseCase register;

    @Autowired
    private DispatchCommandUseCase dispatch;

    @Autowired
    private AgentStore agents;

    @Test
    void daemonComesBackAfterItsSessionIsDisplaced(@TempDir Path dataDir) throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        AgentKeyStore.AgentIdentity identity = new AgentKeyStore(dataDir).loadOrGenerate();
        Instant now = Instant.now();
        String digest = "dm" + UUID.randomUUID().toString().replace("-", "");
        URI endpoint = endpoint();

        codes.save(new EnrollmentRecord(digest, tenant, "web-daemon", "operator", now.plusSeconds(600), null));
        AgentId agentId = register.register(digest, identity.publicKey().toHex(), "1.0.0", now)
                .orElseThrow();

        AgentSettings settings = new AgentSettings(
                endpoint,
                "web-daemon",
                dataDir,
                Duration.ofSeconds(20),
                false,
                "",
                FileRoots.DEFAULT_MAX_FILE_BYTES,
                AgentSettings.DEFAULT_SERVICE_LOG_QUOTA_BYTES,
                null,
                null,
                null,
                null,
                "work=" + dataDir,
                AgentSettings.EXEC_POLICY_ENFORCE,
                null,
                false);
        Thread daemon =
                Thread.ofPlatform().name("daemon-under-test").daemon().start(() -> new AgentDaemon(settings).run());

        try {
            dispatchUntil("web-daemon", tenant, agentId);

            try (AgentSessionClient displacing =
                    new AgentSessionClient(endpoint, "web-daemon", identity.publicKey(), identity.privateKey())) {
                displacing.connect(Duration.ofSeconds(20));
            }

            dispatchUntil("web-daemon after displacement", tenant, agentId);
            assertEquals(1, agents.list(tenant).size(), "reconnection must not enroll a second agent");
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
            assertFalse(daemon.isAlive(), "the daemon ignored its interrupt and is still running");
        }
    }

    /**
     * A machine that is connected and doing nothing is the common case, and it is the case the fleet
     * list gets wrong if nothing beats: the row would keep the timestamp of the last command. This
     * asserts the pair -- the daemon sends beats on its own, and the control plane turns one into
     * last-seen.
     */
    @Test
    void anIdleDaemonKeepsItsLastSeenMoving(@TempDir Path dataDir) throws Exception {
        TenantId tenant = new TenantId(UUID.randomUUID());
        AgentKeyStore.AgentIdentity identity = new AgentKeyStore(dataDir).loadOrGenerate();
        Instant now = Instant.now();
        String digest = "hb" + UUID.randomUUID().toString().replace("-", "");

        codes.save(new EnrollmentRecord(digest, tenant, "web-idle", "operator", now.plusSeconds(600), null));
        AgentId agentId = register.register(digest, identity.publicKey().toHex(), "1.0.0", now)
                .orElseThrow();

        AgentSettings settings = new AgentSettings(
                endpoint(),
                "web-idle",
                dataDir,
                Duration.ofSeconds(20),
                false,
                "",
                FileRoots.DEFAULT_MAX_FILE_BYTES,
                AgentSettings.DEFAULT_SERVICE_LOG_QUOTA_BYTES,
                null,
                null,
                null,
                null,
                "work=" + dataDir,
                AgentSettings.EXEC_POLICY_ENFORCE,
                null,
                false);
        Thread daemon = Thread.ofPlatform().name("idle-daemon").daemon().start(() -> new AgentDaemon(settings).run());

        try {
            dispatchUntil("web-idle", tenant, agentId);
            Instant afterDispatch =
                    agents.findById(tenant, agentId).orElseThrow().lastSeenAt();

            await().atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(250))
                    .alias("an idle agent's last-seen never moved: no heartbeat reached the store")
                    .until(() -> agents.findById(tenant, agentId)
                            .orElseThrow()
                            .lastSeenAt()
                            .isAfter(afterDispatch));
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
            assertFalse(daemon.isAlive(), "the daemon ignored its interrupt and is still running");
        }
    }

    private URI endpoint() {
        return URI.create("ws://localhost:" + port + "/api/v1/agent/session");
    }

    /**
     * The daemon owns the only session for this key, so a successful dispatch is the observable proof
     * that it is connected; retry until the reconnect window closes.
     */
    private void dispatchUntil(String label, TenantId tenant, AgentId agentId) {
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(500))
                .alias(label)
                .until(() -> {
                    try {
                        var result = PermissionContext.legacyEntry(
                                "contract.agentDaemonReconnect.dispatch",
                                () -> dispatch.dispatch(
                                        new Principal("operator", tenant, Set.of(Role.OWNER)),
                                        tenant,
                                        agentId,
                                        new CommandExecutionSpec(
                                                "c-" + UUID.randomUUID(),
                                                List.of(JAVA_BINARY, "-version"),
                                                null,
                                                null,
                                                15_000,
                                                Map.of(),
                                                List.of(),
                                                null),
                                        Instant.now()));
                        return true;
                    } catch (AgentUnreachableException _) {
                        // the daemon owns the only session for this key; until it reconnects there is nothing
                        // to dispatch to, and that is the condition this poll is for
                        return false;
                    }
                });
    }
}
