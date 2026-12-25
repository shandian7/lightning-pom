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
package com.lightningpom.asset.controlplane;

import static com.lightningpom.core.port.FilePullGateway.FilePull;
import static com.lightningpom.core.port.FilePullGateway.Pulled;
import static com.lightningpom.core.port.FilePushGateway.FilePush;
import static com.lightningpom.core.port.FilePushGateway.Pushed;
import static com.lightningpom.core.port.TransferLedger.State;
import static com.lightningpom.core.port.TransferLedger.Transfer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.CancelTransferUseCase;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * A file crosses the boundary, and the rows that say so land in MySQL.
 *
 * <p>Everything here is the assembly: the profile an operator ships, the JDBC ledger that delivery wires, the
 * audit recorder writing into the same chain head. {@code ClusterAssemblyTest} proves that assembly starts and
 * {@code FileInterruptedTransferContractTest} proves the wire; neither has ever put a real transfer's rows
 * through the engine the product runs on. This is also the only place the ledger's MySQL upsert meets a caller
 * that really does re-open a known id — which is precisely the combination a TCK cannot build.
 *
 * <p>The gateways are stand-ins on purpose. Bytes do not care which database is behind them; the rows do. And
 * keeping the socket out is what lets the sharpest assertion here be asked at all: read the row back through
 * a <em>new</em> {@code JdbcTransferLedger}, because a bean asked to prove visibility to other instances,
 * answering from its own cache, proves nothing.
 */
@ActiveProfiles("cluster")
@Tag("cluster-delivery")
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClusterTransferOnMysqlTest {

    private static final byte[] CONTENT =
            "rows that survive an engine change\n".repeat(64).getBytes(StandardCharsets.UTF_8);

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        // This suite is about the transfer rows and their spool, not about audit anchoring; the cluster profile
        // requires a deployment to state its anchoring decision out loud, so say it here.
        registry.add("lightningpom.audit.anchoring", () -> "explicitly-disabled");
        registry.add("lightningpom.internal.token", () -> "cluster-test-token");
        registry.add("spring.datasource.url", () -> System.getProperty("lightningpom.test.mysql.url"));
        registry.add(
                "spring.datasource.username", () -> System.getProperty("lightningpom.test.mysql.username", "root"));
        registry.add("spring.datasource.password", () -> System.getProperty("lightningpom.test.mysql.password", ""));
        registry.add("lightningpom.transfer.spool-directory", () -> "target/cluster-transfer-spool");
    }

    @Autowired
    private PushFileUseCase pushFile;

    @Autowired
    private PullFileUseCase pullFile;

    @Autowired
    private CancelTransferUseCase cancelTransfer;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private TransferLedger ledger;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private StandInPushGateway standInPush;

    @Autowired
    private StandInPullGateway standInPull;

    @Autowired
    private RecordingControl control;

    @TempDir
    Path work;

    @BeforeEach
    void forgetThePreviousTest() {
        standInPush.failWith = null;
        standInPush.whileOpen = null;
        standInPull.failWith = null;
        standInPull.content = new byte[0];
        control.calls.clear();
        assertEquals(
                JdbcTransferLedger.class,
                ledger.getClass(),
                "this class is only meaningful if it is the cluster adapter talking to MySQL");
    }

    @TestConfiguration
    static class StandIns {

        @Bean
        @Primary
        StandInPushGateway standInPushGateway() {
            return new StandInPushGateway();
        }

        @Bean
        @Primary
        StandInPullGateway standInPullGateway() {
            return new StandInPullGateway();
        }

        @Bean
        @Primary
        RecordingControl recordingControl() {
            return new RecordingControl();
        }
    }

    /**
     * The row the cluster deployment promises another instance can read, read the way that other instance
     * would read it: a fresh adapter over the same data source, asked after the transfer closed.
     */
    @Test
    void aRealPushClosesItsRowInMysqlAndAFreshReaderSeesTheNumbersItPromised() throws IOException {
        AgentId id = enroll("mysql-push");
        Path source = Files.write(work.resolve("app.jar"), CONTENT);
        String transferId = UUID.randomUUID().toString();

        Pushed pushed = pushFile.push(
                operator(),
                TenantId.STANDALONE,
                id,
                new FilePush(
                        transferId,
                        source,
                        "apps",
                        "deploy/app.jar",
                        CONTENT.length,
                        OpaqueBytes.fromHex(sha256Hex(CONTENT)),
                        false),
                Instant.now());

        assertEquals(CONTENT.length, pushed.sizeBytes());
        assertEquals(sha256Hex(CONTENT), pushed.sha256().toHex());

        Transfer row = anotherInstance().find(TenantId.STANDALONE, transferId).orElseThrow();
        assertEquals(State.COMPLETED, row.state());
        assertEquals(id, row.agent());
        assertEquals(FileDirection.PUSH, row.direction());
        assertEquals(CONTENT.length, row.sizeBytes());
        assertEquals(CONTENT.length, row.bytesTransferred(), "a closed push reports the bytes it moved");
        assertEquals(sha256Hex(CONTENT), row.sha256());
        assertEquals(
                TransferLedger.pathDigest("apps", "deploy/app.jar"),
                row.pathDigest(),
                "the digest another reader would compute for the same route, and the only thing this table stores");

        assertEquals(List.of(PushFileUseCase.START_ACTION, PushFileUseCase.FINISH_ACTION), actionsFor(transferId));
        assertTrue(eventsFor(transferId).get(1).event().detail().contains("outcome=ok"));
        assertEquals(
                2L,
                count("SELECT COUNT(*) FROM audit_event WHERE target = ?", "file/" + transferId),
                "both events really went into MySQL, not into a cache");
    }

    /**
     * The claim the JDBC adapter exists for, tested at the only moment it can be tested: while the transfer is
     * still moving. The start event and its row commit before the gateway is called, so a reader that never
     * wrote anything can already see an open transfer — that is what "several instances agree" means, and it
     * has to be false the other way round too: no completed row while bytes are still on the wire.
     */
    @Test
    void anOpenTransferIsVisibleAsOpenToAReaderThatDidNotWriteIt() throws IOException {
        AgentId id = enroll("mysql-in-flight");
        Path source = Files.write(work.resolve("open.jar"), CONTENT);
        String transferId = UUID.randomUUID().toString();
        Transfer[] seen = new Transfer[1];
        standInPush.whileOpen = tid ->
                seen[0] = anotherInstance().find(TenantId.STANDALONE, tid).orElseThrow();

        pushFile.push(
                operator(),
                TenantId.STANDALONE,
                id,
                new FilePush(
                        transferId,
                        source,
                        "apps",
                        "deploy/open.jar",
                        CONTENT.length,
                        OpaqueBytes.fromHex(sha256Hex(CONTENT)),
                        false),
                Instant.now());

        assertNotNull(seen[0], "the stand-in read the row before it answered");
        assertEquals(State.IN_FLIGHT, seen[0].state(), "mid-transfer, no reader may see a completed row");
        // Zero here is the *starting* zero, not a statement about progress: this driver is a stand-in that
        // reports nothing. That a real push writes bytes as they arrive is proved where the real gateway is
        // the one driving — `aPushReportsItsBytesAsTheyArrive` in the contract suite.
        assertEquals(0L, seen[0].bytesTransferred());
        assertEquals(transferId, seen[0].transferId());
        assertEquals(
                State.COMPLETED,
                anotherInstance()
                        .find(TenantId.STANDALONE, transferId)
                        .orElseThrow()
                        .state(),
                "the same reader sees it closed once the use case is done");
    }

    /**
     * The prune is a range delete over an index, and it now sits on the path every transfer starts down. So
     * the question this delivery has to answer is not whether it retires old rows — the conformance suite
     * answers that twice, on both engines — but whether it does so while eight transfers start at once on the
     * engine a cluster really runs on. A deadlock that escapes is a failed upload for somebody who asked for
     * nothing but a file; a storm of retried ones is the same cost paid invisibly. One bean stands in for the
     * several instances a production cluster would have: what is being measured is the table's behaviour under
     * concurrent starts, which no instance count changes.
     */
    @Test
    void eightStartsAtOnceRetireTheSameOldRowsAndNoneOfThemLoses() throws Exception {
        AgentId id = enroll("mysql-prune-race");
        Path source = Files.write(work.resolve("race.jar"), CONTENT);
        String tag = UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < 5; i++) {
            ledger.opened(Transfer.beginning(
                    "stale-" + tag + "-" + i,
                    TenantId.STANDALONE,
                    id,
                    FileDirection.PUSH,
                    "apps",
                    "deploy/stale-" + i + ".jar",
                    CONTENT.length,
                    sha256Hex(CONTENT),
                    Instant.now().minus(Duration.ofHours(6))));
        }
        assertEquals(
                5L,
                count("SELECT COUNT(*) FROM file_transfer WHERE transfer_id LIKE ?", "stale-" + tag + "%"),
                "the rows an abandoned driver left are there to be taken away");

        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            ids.add(UUID.randomUUID().toString());
        }
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService starts = Executors.newFixedThreadPool(ids.size());
        List<String> escapes = new CopyOnWriteArrayList<>();
        List<Future<?>> pending = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String transferId = ids.get(i);
            String path = "deploy/race-" + i + ".jar";
            pending.add(starts.submit(() -> {
                try {
                    go.await();
                    // Eight starts race on pool threads, and a ScopedValue does not cross that boundary:
                    // without the named permit every push would be refused before it reached the claim that
                    // retires the stale rows, and the count assertion would read zero work rather than a race.
                    PermissionContext.legacyEntry(
                            "test.clusterTransfer.push",
                            () -> pushFile.push(
                                    operator(),
                                    TenantId.STANDALONE,
                                    id,
                                    new FilePush(
                                            transferId,
                                            source,
                                            "apps",
                                            path,
                                            CONTENT.length,
                                            OpaqueBytes.fromHex(sha256Hex(CONTENT)),
                                            false),
                                    Instant.now()));
                } catch (Throwable escaped) {
                    escapes.add(escaped.getClass().getSimpleName() + ": " + escaped.getMessage());
                }
            }));
        }
        go.countDown();
        for (Future<?> one : pending) {
            one.get(120, TimeUnit.SECONDS);
        }
        starts.shutdown();

        String placeholders = String.join(",", ids.stream().map(ignored -> "?").toList());
        assertEquals(
                0L,
                count("SELECT COUNT(*) FROM file_transfer WHERE transfer_id LIKE ?", "stale-" + tag + "%"),
                "the abandoned rows are retired by starts that had nothing to do with them");
        assertEquals(
                (long) ids.size(),
                count(
                        "SELECT COUNT(*) FROM file_transfer WHERE state = 'COMPLETED'" + " AND transfer_id IN ("
                                + placeholders + ")",
                        ids.toArray()),
                "and every start that began still owns a closed row: " + escapes);
        assertTrue(escapes.isEmpty(), "a transfer that asked for nothing but a file failed: " + escapes);
        System.out.println(
                "[stale-prune] starts=" + ids.size() + " staleSeeded=5 staleLeft=0 escapes=" + escapes.size());
    }

    /**
     * A pull's row is written from numbers the other end declared, so its start cannot know the size and its
     * finish must not pretend to have measured it locally. On this engine both halves have to come out with the
     * agent's digits.
     */
    @Test
    void aPullRecordsTheDeclaredNumbersAndItsRowClosesAsCompleted() throws IOException {
        AgentId id = enroll("mysql-pull");
        String transferId = UUID.randomUUID().toString();
        Path destination = work.resolve("spool/pulled.bin");
        standInPull.content = CONTENT;

        Pulled pulled = pullFile.pull(
                operator(),
                TenantId.STANDALONE,
                id,
                new FilePull(transferId, "apps", "logs/app.log", destination),
                Instant.now());

        assertEquals(CONTENT.length, pulled.sizeBytes());
        Transfer row = anotherInstance().find(TenantId.STANDALONE, transferId).orElseThrow();
        assertEquals(FileDirection.PULL, row.direction());
        assertEquals(State.COMPLETED, row.state());
        assertEquals(
                sha256Hex(CONTENT),
                row.sha256(),
                "a pull can only state its digest at the close, so this is the number the close wrote");
        assertEquals(CONTENT.length, row.sizeBytes(), "and not the zero its row opened with");
        assertEquals(List.of(PullFileUseCase.START_ACTION, PullFileUseCase.FINISH_ACTION), actionsFor(transferId));
        assertTrue(
                eventsFor(transferId).getFirst().event().detail().contains("sizeBytes=undeclared"),
                eventsFor(transferId).getFirst().event().detail());
        assertTrue(
                eventsFor(transferId).get(1).event().detail().contains("sha256=" + sha256Hex(CONTENT)),
                eventsFor(transferId).get(1).event().detail());
    }

    /**
     * Cancel asks three questions of the ledger before it tells anybody anything, and on this delivery the
     * ledger is MySQL. Both answers — "still running, stop it" and "that one already ended" — have to come from
     * rows written by an earlier statement rather than from an in-memory map.
     */
    @Test
    void aCancelTakesItsOwnershipQuestionsFromTheRowsAndRefusesOneThatAlreadyEnded() {
        AgentId id = enroll("mysql-cancel");
        String running = UUID.randomUUID().toString();
        String ended = UUID.randomUUID().toString();
        Instant now = Instant.now();
        TransferLedger other = anotherInstance();

        other.opened(Transfer.beginning(
                running,
                TenantId.STANDALONE,
                id,
                FileDirection.PUSH,
                "apps",
                "deploy/running.jar",
                CONTENT.length,
                sha256Hex(CONTENT),
                now));
        other.opened(Transfer.beginning(
                ended,
                TenantId.STANDALONE,
                id,
                FileDirection.PUSH,
                "apps",
                "deploy/ended.jar",
                CONTENT.length,
                sha256Hex(CONTENT),
                now));
        assertTrue(other.finished(
                TenantId.STANDALONE, ended, State.FAILED, 0L, null, "outcome=failed code=TIMEOUT", now.plusSeconds(5)));

        Transfer row = cancelTransfer.cancel(operator(), TenantId.STANDALONE, id, running, "wrong host", now);
        assertEquals(running, row.transferId());
        assertEquals(List.of(running), control.calls, "the instruction went to the machine, once");
        assertEquals(
                State.IN_FLIGHT,
                other.find(TenantId.STANDALONE, running).orElseThrow().state(),
                "the requester does not get to close the row; the driver does");

        FileTransferRejectedException refused = assertThrows(
                FileTransferRejectedException.class,
                () -> cancelTransfer.cancel(operator(), TenantId.STANDALONE, id, ended, "too late", now));
        assertEquals(ErrorCode.CONFLICT, refused.code());
        assertEquals(
                List.of(CancelTransferUseCase.ACTION),
                actionsFor(running),
                "the cancel is on the chain, and it is the only event this test wrote for that id");
    }

    /**
     * The refusal path has to close the row too, on this engine. An {@code IN_FLIGHT} left behind would tell
     * the next operator that a file is still moving when the machine in front of them was the one that said no.
     */
    @Test
    void apushTheAgentRefusesClosesItsMysqlRowAsFailed() throws IOException {
        AgentId id = enroll("mysql-refused");
        Path source = Files.write(work.resolve("refused.jar"), CONTENT);
        String transferId = UUID.randomUUID().toString();
        standInPush.failWith =
                new FileTransferRejectedException(ErrorCode.NOT_SUPPORTED, "this agent has no file roots");

        FileTransferRejectedException refused = assertThrows(
                FileTransferRejectedException.class,
                () -> pushFile.push(
                        operator(),
                        TenantId.STANDALONE,
                        id,
                        new FilePush(
                                transferId,
                                source,
                                "apps",
                                "deploy/refused.jar",
                                CONTENT.length,
                                OpaqueBytes.fromHex(sha256Hex(CONTENT)),
                                false),
                        Instant.now()));
        assertEquals(ErrorCode.NOT_SUPPORTED, refused.code());

        Transfer row = anotherInstance().find(TenantId.STANDALONE, transferId).orElseThrow();
        assertEquals(State.FAILED, row.state());
        assertTrue(row.detail().contains("NOT_SUPPORTED"), row.detail());
        assertEquals(
                0L,
                count("SELECT COUNT(*) FROM file_transfer WHERE transfer_id = ? AND state = 'IN_FLIGHT'", transferId),
                "nothing this test wrote is left claiming a transfer is still running");
    }

    /**
     * A second adapter over the same data source: the only honest way to ask "would another instance see this".
     */
    private TransferLedger anotherInstance() {
        return new JdbcTransferLedger(new JdbcTemplate(dataSource));
    }

    private List<AuditChainEntry> eventsFor(String transferId) {
        return audit.chainAfter(TenantId.STANDALONE, 0, 500).stream()
                .filter(entry -> entry.event().target().equals("file/" + transferId))
                .toList();
    }

    private List<String> actionsFor(String transferId) {
        return eventsFor(transferId).stream()
                .map(entry -> entry.event().action())
                .toList();
    }

    private long count(String sql, Object... args) {
        Long value = new JdbcTemplate(dataSource)
                .queryForObject(sql, Long.class, Arrays.stream(args).toArray());
        return value == null ? 0L : value;
    }

    /**
     * The caller for the transfer use cases. This context is the asset-operations service, which does not wire
     * identity's LocalAuthentication; the rows and the audit actor only need an OWNER principal.
     */
    private Principal operator() {
        return new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
    }

    /**
     * The name is suffixed because this database outlives the run: the agent store refuses a second machine
     * with the same name, and a test that can only be executed once against a real engine is worth less than
     * the assertion it makes.
     */
    private AgentId enroll(String name) {
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        agents.save(
                new AgentRecord(id, TenantId.STANDALONE, name + "-" + suffix, "key-" + id, "1.0.0", now, now, null));
        return id;
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable on this JVM", e);
        }
    }

    /**
     * Delivers the bytes to the caller's receipt and, if the test asked, takes one look at the ledger first.
     * That look is what makes "visible while in flight" testable at all: the pause belongs to the moment the
     * real gateway would be handing frames across a socket.
     */
    static class StandInPushGateway implements FilePushGateway {

        FileTransferRejectedException failWith;
        Consumer<String> whileOpen;

        @Override
        public Pushed push(AgentRecord agent, FilePush push) {
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(push.source());
            } catch (IOException e) {
                throw new UncheckedIOException("the spooled upload vanished", e);
            }
            if (failWith != null) {
                throw failWith;
            }
            if (whileOpen != null) {
                whileOpen.accept(push.transferId());
            }
            return new Pushed(push.transferId(), bytes.length, OpaqueBytes.fromHex(sha256Hex(bytes)));
        }
    }

    static class StandInPullGateway implements FilePullGateway {

        FileTransferRejectedException failWith;
        byte[] content = new byte[0];

        @Override
        public Pulled pull(AgentRecord agent, FilePull pull) {
            if (failWith != null) {
                throw failWith;
            }
            try {
                Files.createDirectories(pull.destination().getParent());
                Files.write(pull.destination(), content);
            } catch (IOException e) {
                throw new UncheckedIOException("the spool could not be written", e);
            }
            return new Pulled(pull.destination(), content.length, OpaqueBytes.fromHex(sha256Hex(content)));
        }
    }

    /**
     * Records the instruction instead of sending it: the frame and the woken driver are the contract test's
     * subject. What belongs here is that the ownership questions were answered from MySQL rows.
     */
    static class RecordingControl implements FileTransferControl {

        final List<String> calls = new CopyOnWriteArrayList<>();

        @Override
        public boolean cancel(AgentRecord agent, String transferId, String reason) {
            calls.add(transferId);
            return true;
        }
    }
}
