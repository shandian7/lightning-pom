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
package com.lightningpom.contract;

import static com.lightningpom.core.port.FilePullGateway.FilePull;
import static com.lightningpom.core.port.FilePushGateway.FilePush;
import static com.lightningpom.core.port.FilePushGateway.Pushed;
import static com.lightningpom.core.port.TransferLedger.State;
import static com.lightningpom.core.port.TransferLedger.Transfer;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.asset.controlplane.config.TransferConfiguration;
import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.transfer.PullSpoolReconciler;
import com.lightningpom.asset.core.usecase.CancelTransferUseCase;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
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
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.gateway.controlplane.ControlPlaneApplication;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.session.SessionPaths;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A real file crossing a real session, with the cluster delivery's own rows going to MySQL.
 *
 * <p>{@code FileTransferContractTest} proves the wire on the standalone assembly and
 * {@code ClusterTransferOnMysqlTest} proves the rows on the cluster assembly with stand-in gateways. Neither
 * has put bytes on a socket <em>and</em> rows in InnoDB in the same transfer, which is the combination an
 * operator actually ships: the gateway the REST surface calls, the ledger that delivery wires, the chain head
 * that ledger shares. So this runs the assembled use cases against a live agent session and then reads the
 * result back through a <em>new</em> {@code JdbcTransferLedger}, because a bean asked to prove what another
 * connection sees, answering from its own cache, proves nothing.
 *
 * <p>The tenant id is random per run and nothing here depends on a tenant row existing: the chain head is
 * created by its own upsert, the same way a tenant's first event has always created it.
 */
@ActiveProfiles("cluster")
@Tag("cluster-delivery")
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
@Import(FileTransferContractOnMysqlTest.AssetTransferUseCases.class)
@SpringBootTest(
        classes = {ControlPlaneApplication.class, TransferConfiguration.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "lightningpom.transfer.chunk-bytes=4096",
            // This test boots the assembled cluster session path (agentSessionRegistry -> task cipher ->
            // credentialKeyring), and the cluster profile requires an explicit key so every instance can open
            // the same stored asset credentials. The other cluster MySQL tests use stand-in gateways and never
            // reach that bean, which is why only this one needs the key. A test-only all-zero 32-byte key,
            // the same value ClusterAgentSessionContractTest passes to its agent process.
            "lightningpom.asset.credential-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "lightningpom.internal.token=cluster-test-token"
        })
class FileTransferContractOnMysqlTest {

    private static final TenantId TENANT = TenantId.parse(UUID.randomUUID().toString());

    /**
     * Two megabytes in four-kilobyte blocks: five hundred and twelve of them, which is what makes "the
     * transfer is still moving" a fact a cancel can be timed against rather than a guess.
     */
    private static final byte[] CONTENT = payload(2 * 1024 * 1024);

    /** Enough of the file to have reached disk before the instruction is left on the row. */
    private static final int CANCEL_AFTER_BYTES = 256 * 1024;

    private static final Path SPOOL = Path.of("target", "cluster-contract-spool-" + UUID.randomUUID());

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        // This suite is about file-transfer contracts, not about audit anchoring; the cluster profile requires a
        // deployment to state its anchoring decision out loud, so say it here.
        registry.add("lightningpom.audit.anchoring", () -> "explicitly-disabled");
        registry.add("spring.datasource.url", () -> System.getProperty("lightningpom.test.mysql.url"));
        registry.add(
                "spring.datasource.username", () -> System.getProperty("lightningpom.test.mysql.username", "root"));
        registry.add("spring.datasource.password", () -> System.getProperty("lightningpom.test.mysql.password", ""));
        registry.add("lightningpom.transfer.spool-directory", SPOOL::toString);
    }

    /**
     * The gateway assembly owns the live agent socket; the transfer use cases belong to asset-operations.
     * Importing AssetOperationsConfiguration wholesale would collide with the gateway's own transferSpool and
     * dockerGateway beans, so this contract wires only the three use cases it drives.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class AssetTransferUseCases {

        /** Same spool directory as the gateway's own TransferSpool; the asset type is a separate class. */
        @Bean
        TransferSpool spool(@Value("${lightningpom.transfer.spool-directory:}") String spool) {
            Path directory = spool.isBlank()
                    ? Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-file-spool")
                    : Path.of(spool);
            return new TransferSpool(directory, 268_435_456L);
        }

        @Bean
        PullSpoolReconciler pullSpoolReconciler(TransferLedger ledger, AuditRecorder audit, UnitOfWork unitOfWork) {
            return new PullSpoolReconciler(ledger, audit, unitOfWork);
        }

        @Bean
        PullFileUseCase pullFileUseCase(
                AgentStore agents,
                FilePullGateway transfers,
                AuditRecorder audit,
                TransferLedger ledger,
                UnitOfWork unitOfWork,
                TransferSpool spool,
                PullSpoolReconciler reconciler,
                AuditGapCounter auditGaps) {
            return new PullFileUseCase(
                    agents, transfers, audit, ledger, unitOfWork, spool, reconciler, Duration.ofHours(4), auditGaps);
        }

        @Bean
        CancelTransferUseCase cancelTransferUseCase(
                AgentStore agents,
                TransferLedger ledger,
                FileTransferControl control,
                AuditRecorder audit,
                UnitOfWork unitOfWork) {
            return new CancelTransferUseCase(agents, ledger, control, audit, unitOfWork);
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private RegisterAgentUseCase register;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AgentSessionHandler sessions;

    @Autowired
    private PushFileUseCase pushFile;

    @Autowired
    private PullFileUseCase pullFile;

    @Autowired
    private CancelTransferUseCase cancelTransfer;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private TransferLedger ledger;

    @Autowired
    private DataSource dataSource;

    /**
     * The whole point of this class is that the delivery under test is the one that ships to MySQL, so the
     * first assertion is about which adapter was assembled — a fallback to the in-memory ledger would make
     * every later row assertion a placebo.
     */
    @BeforeEach
    void theAssemblyUnderTestIsTheClusterOne() {
        assertEquals(
                JdbcTransferLedger.class,
                ledger.getClass(),
                "this class only means something if the row it writes lives in MySQL");
    }

    @Test
    void aRealPushOverARealSessionLandsOnTheAgentsDiskAndClosesItsRowInMysql(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("mysql-push");
        String transferId = UUID.randomUUID().toString();

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));

            Pushed pushed = pushFile.push(
                    operator(),
                    TENANT,
                    agent.record().id(),
                    new FilePush(transferId, source, "apps", "deploy.bin", CONTENT.length, sha256Of(CONTENT), false),
                    Instant.now());

            assertEquals(transferId, pushed.transferId());
            assertArrayEquals(
                    CONTENT,
                    Files.readAllBytes(root.resolve("deploy.bin")),
                    "the bytes that crossed the wire are the bytes on the customer's disk");

            Transfer row = readBack(transferId);
            assertEquals(State.COMPLETED, row.state(), "the row a real transfer leaves behind: " + row.detail());
            assertEquals(CONTENT.length, row.sizeBytes());
            assertEquals(CONTENT.length, row.bytesTransferred(), "a completed row reports the bytes it actually moved");
            assertEquals(sha256Hex(CONTENT), row.sha256());

            List<String> actions = actionsFor(transferId);
            assertEquals(
                    List.of("file.push.start", "file.push.finish"),
                    actions,
                    "the chain carries the same transfer's pair, in order");
            assertTrue(
                    AuditChain.firstViolation(chain()).isEmpty(),
                    "and the MySQL chain is still verifiable after a real transfer: "
                            + AuditChain.firstViolation(chain()));
        }
    }

    @Test
    void aRealPullOverARealSessionComesBackWholeAndClosesItsRowInMysql(@TempDir Path agentHome) throws Exception {
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Files.write(root.resolve("published.bin"), CONTENT);
        Enrolled agent = enroll("mysql-pull");
        String transferId = UUID.randomUUID().toString();

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));

            var pulled = pullFile.pull(
                    operator(),
                    TENANT,
                    agent.record().id(),
                    new FilePull(transferId, "apps", "published.bin", agentHome.resolve("taken.bin")),
                    Instant.now());

            assertArrayEquals(
                    CONTENT,
                    Files.readAllBytes(pulled.destination()),
                    "what the control plane handed back is the agent's file, byte for byte");
            assertEquals(CONTENT.length, pulled.sizeBytes());

            Transfer row = readBack(transferId);
            assertEquals(State.COMPLETED, row.state(), "a pull's row closes too: " + row.detail());
            assertEquals(CONTENT.length, row.bytesTransferred());
            assertEquals(List.of("file.pull.start", "file.pull.finish"), actionsFor(transferId));
            assertTrue(AuditChain.firstViolation(chain()).isEmpty());
        }
    }

    /**
     * The cancel goes through the use case, so the instruction is written by one MySQL connection and honoured
     * by the driver reading it through another — exactly the cross-connection handoff under test, and
     * here it is exercised with bytes actually in flight rather than with an instruction planted beforehand.
     */
    @Test
    void aCancelLeftOnTheMysqlRowStopsARealTransferAndForgetsItsPartial(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("mysql-cancel");
        String transferId = UUID.randomUUID().toString();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean reportedSuccess = new AtomicBoolean(true);

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            Thread sender = Thread.ofVirtual().start(() -> {
                try {
                    // A virtual thread is still a thread boundary: the permit the test extension bound on
                    // the test method does not reach here, and without it the push is refused before a
                    // single byte moves, which reads as "the transfer never grew" rather than as a refusal.
                    PermissionContext.legacyEntry(
                            "contract.fileTransferOnMysql.push",
                            () -> pushFile.push(
                                    operator(),
                                    TENANT,
                                    agent.record().id(),
                                    new FilePush(
                                            transferId,
                                            source,
                                            "apps",
                                            "cancelled.bin",
                                            CONTENT.length,
                                            sha256Of(CONTENT),
                                            false),
                                    Instant.now()));
                    reportedSuccess.set(false);
                } catch (Throwable cancelled) {
                    reportedSuccess.set(false);
                    failure.set(cancelled);
                }
            });

            awaitPartialGrowth(partialOf(agentHome, transferId));
            cancelTransfer.cancel(
                    operator(),
                    TENANT,
                    agent.record().id(),
                    transferId,
                    "the operator changed their mind",
                    Instant.now());
            sender.join(Duration.ofSeconds(60));

            assertFalse(reportedSuccess.get(), "the push reported success after it was cancelled");
            FileTransferRejectedException rejected = assertInstanceOf(
                    FileTransferRejectedException.class,
                    failure.get(),
                    "a cancel is an answer, not a lost session: " + failure.get());
            assertEquals(ErrorCode.CANCELLED, rejected.code());

            Transfer row = readBack(transferId);
            assertEquals(State.CANCELLED, row.state(), "the cancelled row is closed in MySQL: " + row.detail());
            assertTrue(
                    row.detail().contains("the operator changed their mind"),
                    "and says why, on the row another instance can read: " + row.detail());

            assertFalse(Files.exists(root.resolve("cancelled.bin")), "a cancelled push publishes nothing");
            assertFalse(
                    Files.exists(partialOf(agentHome, transferId)),
                    "the partial is forgotten, because a resume nobody asked for is somebody else's half-file");
            assertFalse(Files.exists(sidecarOf(agentHome, transferId)));

            List<String> actions = actionsFor(transferId);
            assertEquals(
                    List.of("file.push.start", "file.transfer.cancel", "file.push.finish"),
                    actions,
                    "the instruction is on the chain between the start and the terminal record");
            assertTrue(AuditChain.firstViolation(chain()).isEmpty());

            pushFile.push(
                    operator(),
                    TENANT,
                    agent.record().id(),
                    new FilePush(
                            UUID.randomUUID().toString(),
                            source,
                            "apps",
                            "after-cancel.bin",
                            CONTENT.length,
                            sha256Of(CONTENT),
                            false),
                    Instant.now());
            assertArrayEquals(
                    CONTENT,
                    Files.readAllBytes(root.resolve("after-cancel.bin")),
                    "the cancel ended one transfer, not the session");
        }
    }

    private Transfer readBack(String transferId) {
        return new JdbcTransferLedger(new JdbcTemplate(dataSource))
                .find(TENANT, transferId)
                .orElseThrow(() -> new AssertionError("no row " + transferId + " in MySQL"));
    }

    private List<AuditChainEntry> chain() {
        return audit.chainAfter(TENANT, 0, 500);
    }

    private List<String> actionsFor(String transferId) {
        return chain().stream()
                .filter(entry -> ("file/" + transferId).equals(entry.event().target()))
                .map(entry -> entry.event().action())
                .toList();
    }

    private static Principal operator() {
        return new Principal("mysql-contract-operator", TENANT, Set.of(Role.OWNER));
    }

    private void awaitPartialGrowth(Path partial) throws Exception {
        await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(20))
                .alias("the transfer wrote " + CANCEL_AFTER_BYTES + " bytes to " + partial)
                .until(() -> Files.exists(partial) && Files.size(partial) >= CANCEL_AFTER_BYTES);
    }

    private static Path partialOf(Path agentHome, String transferId) {
        return agentHome.resolve("agent-data").resolve("file-partials").resolve(transferId + ".partial");
    }

    private static Path sidecarOf(Path agentHome, String transferId) {
        return agentHome.resolve("agent-data").resolve("file-partials").resolve(transferId + ".meta");
    }

    private Enrolled enroll(String name) {
        Instant now = Instant.now();
        String digest = "mc" + UUID.randomUUID().toString().replace("-", "");
        codes.save(new EnrollmentRecord(digest, TENANT, name, "operator", now.plusSeconds(300), null));
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        AgentId agentId = register.register(digest, publicKey.toHex(), "1.0.0", now)
                .orElseThrow(() -> new AssertionError("enrollment was refused"));
        AgentRecord record =
                agents.findById(TENANT, agentId).orElseThrow(() -> new AssertionError("the agent row vanished"));
        return new Enrolled(record, publicKey, pair.getPrivate());
    }

    private AgentSessionClient connectWithFiles(Enrolled agent, Path agentHome, Path root) throws IOException {
        AgentFileRoles files =
                AgentFileRoles.open(FileRoots.parse("apps=" + root, 1L << 26), agentHome.resolve("agent-data"));
        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        return new AgentSessionClient(endpoint, agent.record().name(), agent.publicKey(), agent.privateKey(), files);
    }

    private record Enrolled(AgentRecord record, OpaqueBytes publicKey, PrivateKey privateKey) {}

    private static byte[] payload(int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++) {
            bytes[i] = (byte) (i * 31 + 7);
        }
        return bytes;
    }

    private static OpaqueBytes sha256Of(byte[] content) {
        return OpaqueBytes.of(digest(content));
    }

    private static String sha256Hex(byte[] content) {
        return HexFormat.of().formatHex(digest(content));
    }

    private static byte[] digest(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException absent) {
            throw new IllegalStateException("SHA-256 unavailable on this JVM", absent);
        }
    }
}
