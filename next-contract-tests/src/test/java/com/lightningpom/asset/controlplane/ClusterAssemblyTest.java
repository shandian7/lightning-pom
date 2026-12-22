package com.lightningpom.asset.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.client.LoginThrottle;
import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.asset.infra.jdbc.throttle.JdbcLoginThrottle;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.gateway.infra.jdbc.session.JdbcAgentSessionRegistry;
import com.lightningpom.gateway.infra.jdbc.session.JdbcAgentSessionTaskStore;
import com.lightningpom.identity.core.identity.LocalAuthentication;
import com.lightningpom.identity.core.usecase.CreateTenantUseCase;
import com.lightningpom.identity.core.usecase.SelectTenantUseCase;
import com.lightningpom.pipeline.client.AgentSessionHandler;
import com.lightningpom.platform.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.platform.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.unit.DataSize;

/**
 * Assembles the whole control plane with Spring Cloud Alibaba on the classpath, using the same
 * cluster configuration an operator would ship with.
 *
 * <p>What this does prove: bean wiring, auto-configuration ordering and the logging stack survive
 * coexisting with nacos-config, nacos-client and Sentinel on Boot 4.1. That combination fails at
 * startup rather than at compile time, and nothing else here exercised it.
 *
 * <p>What this does not prove: anything about MySQL. The database for this run is SQLite on purpose, so that a
 * cluster build carries no external requirement; SQLite is not a fallback for a missing server. The dialect, the
 * row-level behaviour of the cluster deployment and a live Nacos serving {@code lightningpom.yaml} are covered by
 * opt-in runs against a locally started server — the {@code next-infra-jdbc} suite and the
 * {@code -Dlightningpom.test.mysql.url} gates for the database, {@code ClusterConfigOnNacosTest} behind
 * {@code LIGHTNINGPOM_NACOS_ADDR} for Nacos — not by Testcontainers, which this project does not use. The commands
 * are in the handoff's §10.
 */
@ActiveProfiles("cluster")
@Tag("cluster-delivery")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClusterAssemblyTest {

    private static final String DATABASE = "target/cluster-assembly-" + UUID.randomUUID() + ".db";
    private static final String BOOTSTRAP_LOGIN = "cluster_admin";
    private static final String BOOTSTRAP_PASSWORD = "cluster-operator-secret";

    /**
     * SQLite by default so the cluster build has no external requirement. When
     * {@code lightningpom.test.mysql.url} is set the same context starts against real MySQL, which is the
     * only way to exercise the datasource defaults of application-cluster.yml and the MySQL DDL through
     * the assembled application. The schema it points at has to be empty: the bootstrap admin assertion
     * below is about a first start, and a leftover account would legitimately skip it.
     */
    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("lightningpom.security.bootstrap-admin-login", () -> BOOTSTRAP_LOGIN);
        registry.add("lightningpom.security.bootstrap-admin-password", () -> BOOTSTRAP_PASSWORD);
        // This scenario is about the cluster's session and assembly wiring, not about audit anchoring; the
        // cluster profile requires a deployment to state its anchoring decision out loud, so say it here.
        registry.add("lightningpom.audit.anchoring", () -> "explicitly-disabled");

        String mysql = System.getProperty("lightningpom.test.mysql.url");

        if (mysql == null || mysql.isBlank()) {
            registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
            registry.add("spring.datasource.driver-class-name", () -> "org.sqlite.JDBC");
            return;
        }

        registry.add("spring.datasource.url", () -> mysql);
        registry.add(
                "spring.datasource.username", () -> System.getProperty("lightningpom.test.mysql.username", "root"));
        registry.add("spring.datasource.password", () -> System.getProperty("lightningpom.test.mysql.password", ""));
    }

    @LocalServerPort
    private int port;

    @Autowired
    private RegisterAgentUseCase register;

    @Autowired
    private DispatchCommandUseCase dispatch;

    @Autowired
    private CommandGateway gateway;

    @Autowired
    private AgentSessionHandler sessionHandler;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private LocalAuthentication authentication;

    @Autowired
    private LoginThrottle throttle;

    @Autowired
    private PushFileUseCase pushFile;

    @Autowired
    private PullFileUseCase pullFile;

    @Autowired
    private TransferSpool spool;

    @Autowired
    private TransferLedger ledger;

    @Autowired
    private CommandAbortStore aborts;

    @Autowired
    private RunningCommandStore running;

    @Autowired
    private AgentSessionRegistry sessionRegistry;

    @Autowired
    private AgentSessionTaskStore sessionTasks;

    @Autowired
    private Environment environment;

    @Autowired
    private JdbcIndexedSessionRepository sessionRepository;

    @Autowired
    private CreateTenantUseCase createTenant;

    @Autowired
    private SelectTenantUseCase selectTenant;

    @Autowired
    private TenantStore tenantStore;

    @Autowired
    private UserStore users;

    @Test
    void controlPlaneAssemblesOnTheClusterClasspath() {
        assertNotNull(register);
        assertNotNull(dispatch);
        assertNotNull(gateway);
        assertNotNull(sessionHandler);
        assertNotNull(audit);
        assertTrue(port > 0, "the servlet stack should have started");
    }

    @Test
    void migrationsWereAppliedAgainstTheClusterProfile() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        Instant now = Instant.now();
        String digest = "ca-" + UUID.randomUUID();

        codes.save(new EnrollmentRecord(digest, tenant, "web-01", "operator", now.plusSeconds(300), null));

        assertEquals(digest, codes.find(digest).orElseThrow().digest());
        assertTrue(agents.list(tenant).isEmpty(), "fresh schema should hold no agents for a new tenant");
    }

    /**
     * The same first-operator path, started the way a cluster deployment starts. The tenant it lands in
     * is still the standalone id, because nothing resolves a tenant from a request yet; that is what
     * lightningpom.security.bootstrap-admin-tenant is there for.
     */
    @Test
    void theClusterProfileStillBootstrapsASignableInOwner() {
        Principal principal = authentication
                .authenticate(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD.toCharArray(), TenantId.STANDALONE)
                .orElseThrow();

        assertEquals(Set.of(Role.OWNER), principal.roles());
    }

    /**
     * Several instances have to agree about who has spent their attempts, so the clustered assembly must
     * hold the shared implementation. Asserting the assembled type is the only way to check a profile
     * choice: no source-level rule can see which adapter a delivery wires.
     */
    @Test
    void theClusterDeliverySharesLoginCounters() {
        assertEquals(JdbcLoginThrottle.class, throttle.getClass());
    }

    /**
     * Several instances have to agree about what is moving, or an operator at the second one sees an empty
     * list while a file is halfway across the network. Visibility is not the same as control: the session
     * still belongs to whichever instance holds the socket, which is exactly why cancel has to check
     * ownership here rather than assume it.
     */
    @Test
    void theClusterDeliverySharesTheTransferLedger() {
        assertEquals(JdbcTransferLedger.class, ledger.getClass());
    }

    /**
     * The row an operator's abort lands on has to be readable by the instance holding the session, which is
     * not necessarily this one. Sharing the table is the whole mechanism; what it does not buy is delivery,
     * and the driver that would consume these rows does not exist yet.
     */
    @Test
    void theClusterDeliverySharesTheAbortInbox() {
        assertEquals(JdbcCommandAbortStore.class, aborts.getClass());
    }

    @Test
    void theClusterDeliverySharesAgentSocketRoutesAndTasks() {
        assertEquals(JdbcAgentSessionRegistry.class, sessionRegistry.getClass());
        assertEquals(JdbcAgentSessionTaskStore.class, sessionTasks.getClass());
    }

    @Test
    void theClusterDeliverySharesTheRunningCommandMirror() {
        assertEquals(JdbcRunningCommandStore.class, running.getClass());
    }

    /**
     * The operator's session is the row pair V45 creates in the shared database, not a map in this instance
     * (A-8): a request that lands on another instance finds the signed-in session, which is what lets a load
     * balancer stop pinning a browser to the instance that signed it in. The class assertion is the same shape
     * as the throttle and ledger ones - no source-level rule can see which session store a delivery wires. The
     * two config assertions beside it say the schema is Flyway's rather than Boot's initializer (the initializer
     * would create it as the runtime account, whose DDL grant db/deploy/mysql-privileges.sql withholds) and that
     * the cookie a browser has always presented kept the container's name. The behaviour itself - a second
     * instance reading the session, logout and eviction deleting it - is {@code ClusterSessionStoreTest}.
     */
    @Test
    void theClusterDeliverySharesOperatorSessions() {
        assertEquals(JdbcIndexedSessionRepository.class, sessionRepository.getClass());
        assertEquals("never", environment.getProperty("spring.session.jdbc.initialize-schema"));
        assertEquals("JSESSIONID", environment.getProperty("server.servlet.session.cookie.name"));
    }

    /**
     * A second tenant, founded and entered through the assembled beans, on whichever engine this run got.
     *
     * <p>This is the cluster delivery's own claim about multi-tenancy: the registry writes, the membership
     * table holds roles per tenant, and the per-tenant chain head allocates for a tenant that never had an
     * event. The same path runs on SQLite in {@code TenantApiTest}; MySQL is where a collation or a keyed
     * insert would actually bite, and this class is the only one that starts the cluster assembly against a
     * real server.
     */
    @Test
    void theClusterDeliveryCanFoundAndEnterASecondTenant() {
        Principal owner = authentication
                .authenticate(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD.toCharArray(), TenantId.STANDALONE)
                .orElseThrow();

        TenantId second = createTenant.create(owner, "cluster plant", Instant.now());

        assertEquals("cluster plant", tenantStore.displayNameOf(second).orElseThrow());
        assertEquals(
                Set.of(Role.OWNER),
                users.rolesOf(UUID.fromString(owner.id()), second),
                "the founder is the tenant's first and only member");

        Principal moved = selectTenant.select(owner, second, Instant.now());
        assertEquals(second, moved.tenant());
        assertEquals(Set.of(Role.OWNER), moved.roles());

        assertEquals(
                List.of(CreateTenantUseCase.ACTION, SelectTenantUseCase.ACTION),
                actionsIn(second),
                "its chain starts at one, on its own head, with the acts that founded and entered it");
    }

    /** The action names of one tenant's chain, in order. */
    private List<String> actionsIn(TenantId tenant) {
        return audit.chainAfter(tenant, 0, 10).stream()
                .map(entry -> entry.event().action())
                .toList();
    }

    /**
     * The cluster profile deliberately repeats no {@code lightningpom.*} key: {@code application.yml} is loaded
     * for both deliveries, so the transfer numbers an operator sets with {@code LIGHTNINGPOM_TRANSFER_*} are the
     * ones a cluster start uses. Worth asserting instead of assuming — a profile that quietly re-declared the
     * ceiling would change what a deployment accepts without touching a line of code.
     *
     * <p>The multipart limit is the sharper half of this test. It is written as a placeholder onto the
     * platform's own ceiling, and if that reference ever broke Spring Boot would fall back to its 1 MB
     * default: every larger upload would be refused by the container before this project's code saw it.
     */
    @Test
    void theClusterProfileCarriesTheTransferCeilingsTheCodeEnforces() {
        assertEquals(131_072L, environment.getProperty("lightningpom.transfer.chunk-bytes", Long.class));
        assertEquals(268_435_456L, environment.getProperty("lightningpom.transfer.max-file-bytes", Long.class));
        assertEquals(
                DataSize.ofBytes(268_435_456L),
                environment.getProperty("spring.servlet.multipart.max-file-size", DataSize.class));
        assertEquals(15_000L, environment.getProperty("lightningpom.agent.heartbeat-interval-millis", Long.class));

        assertNotNull(pushFile);
        assertNotNull(pullFile);
        assertNotNull(spool);
    }
}
