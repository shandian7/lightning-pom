package com.lightningpom.contract;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.controlplane.ControlPlaneApplication;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.controlplane.session.CancelWatch;
import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.controlplane.session.WebSocketFilePullGateway;
import com.lightningpom.controlplane.session.WebSocketFilePushGateway;
import com.lightningpom.controlplane.transfer.TransferSpool;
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
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePushGateway.FilePush;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.PullFileUseCase;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.FileOpenAck;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.session.SessionPaths;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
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
 * A real file crossing a real session, in both directions: the control plane pushes and the agent publishes, then
 * the control plane pulls and becomes the one that must verify before it publishes.
 *
 * <p>This is the slice that shows the protocol is more than a set of records. The handshake, the per-block
 * digests and the publish-only-if-verified rule are exercised over an actual WebSocket, and the agent's own
 * root policy — not the sender's wish — decides what reaches disk.
 */
@SpringBootTest(
        classes = ControlPlaneApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "lightningpom.transfer.chunk-bytes=4096")
@Tag("standalone-delivery")
class FileTransferContractTest {

    private static final String DATABASE = "target/contract-push-" + UUID.randomUUID() + ".db";

    /**
     * About eleven kilobytes: small enough to be instant, big enough to be several blocks, so the window and
     * the cumulative acks are actually exercised rather than short-circuited by a one-block file.
     */
    private static final byte[] CONTENT = "lightningpom file transfer over the agent's outbound session\n"
            .repeat(200)
            .getBytes(StandardCharsets.UTF_8);

    private static final int CHUNK_BYTES = 4 * 1024;

    private static final Path SPOOL = Path.of("target", "pull-spool");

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
    private AgentStore agents;

    @Autowired
    private AgentSessionHandler sessions;

    @Autowired
    private PushFileUseCase pushFile;

    @Autowired
    private PullFileUseCase pullFile;

    @Autowired
    private AuditRecorder audit;

    @Test
    void pushLandsTheFileInsideTheRootTheAgentChoseToExpose(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.txt"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-push");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            push(agent.record(), source, "deploy.txt", false);
        }

        assertArrayEquals(
                CONTENT,
                Files.readAllBytes(root.resolve("deploy.txt")),
                "the delivered file must be byte-identical to the source");
        Path workspace = PartialTransfer.workspaceUnder(agentHome.resolve("agent-data"));
        try (var leftovers = Files.list(workspace)) {
            assertEquals(0, leftovers.count(), "a finished transfer leaves no partial and no sidecar");
        }
    }

    @Test
    void replacingAnExistingFileHasToBeSaidOutLoud(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.txt"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Files.write(root.resolve("deploy.txt"), "the old content".getBytes(StandardCharsets.UTF_8));
        Enrolled agent = enroll("web-replace");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));

            FileTransferRejectedException refused = assertThrows(
                    FileTransferRejectedException.class, () -> push(agent.record(), source, "deploy.txt", false));
            assertEquals(ErrorCode.INVALID_REQUEST, refused.code());
            assertEquals(
                    "the old content",
                    Files.readString(root.resolve("deploy.txt")),
                    "a refused push must leave the existing file exactly as it was");

            push(agent.record(), source, "deploy.txt", true);
        }
        assertArrayEquals(CONTENT, Files.readAllBytes(root.resolve("deploy.txt")), "an explicit replace replaces");
    }

    /**
     * The frame the agent answers with grows with the file, and nothing in the application was watching that.
     * A fresh transfer's {@code FILE_OPEN_ACK} lists every block index the receiver still needs, so at this
     * class's 4 KiB chunks a sixteen-megabyte push is answered by a 19 441-character frame — legal under
     * {@code next-protocol}'s 262 144-character cap, and over the servlet container's default inbound text
     * buffer of 8 KiB, which the container answers by <em>closing the session</em>. Nothing on either side
     * names a size: the control plane reports "the agent did not answer" and the agent reports a reconnect.
     *
     * <p>So this asserts the largest thing the wire has to survive: a file whose acknowledgement is three times
     * the container's default arrives byte for byte, on a session that stayed open, and that same session
     * still carries the next transfer.
     */
    @Test
    void aFileWhoseOpenAckExceedsTheContainerDefaultStillArrivesWhole(@TempDir Path agentHome) throws Exception {
        byte[] large = new byte[16 * 1024 * 1024];
        for (int i = 0; i < large.length; i++) {
            large[i] = (byte) (i * 31 + 7);
        }
        Path source = Files.write(agentHome.resolve("large.bin"), large);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-large-ack");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root, 1L << 26)) {
            client.connect(Duration.ofSeconds(15));

            push(agent.record(), source, "large.bin", false);

            assertArrayEquals(
                    large,
                    Files.readAllBytes(root.resolve("large.bin")),
                    "the transfer the container used to drop has to arrive whole");
            push(agent.record(), Files.write(agentHome.resolve("small.bin"), CONTENT), "small.bin", false);
            assertArrayEquals(
                    CONTENT,
                    Files.readAllBytes(root.resolve("small.bin")),
                    "and the session that carried it is still a working session");
        }
    }

    /**
     * Raising the container's buffer moved the cliff, it did not remove it. The answer the agent owes lists
     * every block it still needs, so a small block size is a ceiling on the file as well as on the frame:
     * measured against the encoder, one frame runs out at 45 517 blocks, which at one byte per block is forty-
     * five kilobytes of file. A push past that used to lose the session — the container closes over a frame it
     * cannot buffer, the operator reads "the agent did not answer", and the agent reads a reconnect.
     *
     * <p>So this asserts the refusal instead: the sender stops its own geometry before a byte goes out, says
     * the block count and the limit and the block size that would have worked, and leaves the session intact
     * for the next transfer.
     */
    @Test
    void aPushWhoseAnswerWouldNotFitOneFrameIsRefusedBeforeTheSessionIsUsed(@TempDir Path agentHome) throws Exception {
        byte[] wide = new byte[FileOpenAck.MAX_MISSING_BLOCKS + 1];
        Arrays.fill(wide, (byte) 7);
        Path source = Files.write(agentHome.resolve("wide.bin"), wide);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-frame-budget");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root, 1L << 26)) {
            client.connect(Duration.ofSeconds(15));

            StandingInLedger geometry = new StandingInLedger();
            WebSocketFilePushGateway oneBytePerBlock = new WebSocketFilePushGateway(
                    sessions, new CancelWatch(geometry), new ProgressWatch(geometry), 1, Duration.ofMinutes(10));
            FileTransferRejectedException refused = assertThrows(
                    FileTransferRejectedException.class,
                    () -> oneBytePerBlock.push(
                            agent.record(),
                            new FilePush(
                                    UUID.randomUUID().toString(),
                                    source,
                                    "apps",
                                    "wide.bin",
                                    wide.length,
                                    sha256Of(source),
                                    false)));

            assertEquals(
                    ErrorCode.TOO_LARGE,
                    refused.code(),
                    "a geometry the deployment cannot carry is a size, not a bad path: " + refused.getMessage());
            assertTrue(refused.getMessage().contains("45001"), refused.getMessage());
            assertTrue(
                    refused.getMessage().contains("At least 2 bytes per block"),
                    "the refusal is owed the block size that would have answered it: " + refused.getMessage());
            assertTrue(
                    refused.getMessage().contains("lightningpom.transfer.chunk-bytes"),
                    "and it names the knob this deployment has, which is the one the operator can turn: "
                            + refused.getMessage());
            assertFalse(Files.exists(root.resolve("wide.bin")), "a refused push lands nothing");

            push(agent.record(), Files.write(agentHome.resolve("after.bin"), CONTENT), "after.bin", false);
            assertArrayEquals(
                    CONTENT,
                    Files.readAllBytes(root.resolve("after.bin")),
                    "and the session the refusal cost nothing on still carries the next transfer");
        }
    }

    /**
     * What a row looked like while a transfer was running used to be a matter of faith. Two real JVMs settled
     * it on 2026-11-04: an 800 MB push whose row reported zero bytes and its opening timestamp for the whole
     * first six seconds, because nothing between {@code opened} and {@code finished} ever wrote the row. So
     * this asserts over a real socket, through the real gateway, that the reports arrive — more than one for a
     * two-megabyte file, never going backwards, never claiming more than the file is, and costing the transfer
     * nothing.
     */
    @Test
    void aPushReportsItsBytesAsTheyArrive(@TempDir Path agentHome) throws Exception {
        byte[] data = new byte[2 * 1024 * 1024];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31 + 7);
        }
        Path source = Files.write(agentHome.resolve("moving.bin"), data);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-progress");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root, 1L << 26)) {
            client.connect(Duration.ofSeconds(15));

            // The row has to exist before the driver can report into it: the use case is what normally opens
            // it, and this test drives the gateway directly, as every other test in this class does.
            String transferId = UUID.randomUUID().toString();
            StandingInLedger ledger = new StandingInLedger();
            ledger.opened(new TransferLedger.Transfer(
                    transferId,
                    agent.record().tenant(),
                    agent.record().id(),
                    FileDirection.PUSH,
                    TransferLedger.pathDigest("apps", "moving.bin"),
                    data.length,
                    sha256Of(source).toHex(),
                    TransferLedger.State.IN_FLIGHT,
                    0L,
                    "",
                    Instant.now(),
                    Instant.now(),
                    Instant.now()));
            new WebSocketFilePushGateway(
                            sessions,
                            new CancelWatch(ledger),
                            new ProgressWatch(ledger),
                            CHUNK_BYTES,
                            Duration.ofMinutes(10))
                    .push(
                            agent.record(),
                            new FilePush(
                                    transferId, source, "apps", "moving.bin", sizeOf(source), sha256Of(source), false));
            List<Long> reports = ledger.progressReports();

            assertFalse(reports.isEmpty(), "the driver said nothing about a two-megabyte transfer");
            assertTrue(
                    reports.stream().sorted().toList().equals(reports),
                    "a report never walks the bytes backwards: " + reports);
            assertTrue(
                    reports.get(reports.size() - 1) >= ProgressWatch.MIN_BYTES,
                    "and at least one megabyte was named, which is the floor the row is written on: " + reports);
            assertTrue(
                    reports.stream().allMatch(bytes -> bytes <= data.length),
                    "nothing beyond the file it was declared as: " + reports);
            assertArrayEquals(
                    data, Files.readAllBytes(root.resolve("moving.bin")), "the reports cost the transfer nothing");
        }
    }

    /**
     * The path is checked by the agent rather than by the sender, so an escaping relative path has to be
     * refused at the far end, and it must leave nothing outside the root.
     */
    @Test
    void aPathThatClimbsOutOfTheRootIsRefusedByTheAgent(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.txt"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-escape");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            FileTransferRejectedException refused = assertThrows(
                    FileTransferRejectedException.class, () -> push(agent.record(), source, "../escaped.txt", false));
            assertTrue(refused.getMessage().contains(".."), refused.getMessage());
        }

        assertFalse(Files.exists(agentHome.resolve("escaped.txt")), "nothing may land outside the root");
        assertFalse(Files.exists(root.resolve("escaped.txt")));
    }

    /**
     * An agent that never advertised the capability ignores frames it does not understand, so the control
     * plane has to refuse first. If it did not, the caller would wait for an ack that is never coming.
     */
    @Test
    void anAgentWithoutFileRootsIsRefusedBeforeAnyBytesAreSent(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.txt"), CONTENT);
        Enrolled agent = enroll("web-nofiles");
        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);

        try (AgentSessionClient client =
                new AgentSessionClient(endpoint, "web-nofiles", agent.publicKey(), agent.privateKey())) {
            client.connect(Duration.ofSeconds(15));

            FileTransferRejectedException refused = assertThrows(
                    FileTransferRejectedException.class, () -> push(agent.record(), source, "deploy.txt", false));
            assertEquals(ErrorCode.NOT_SUPPORTED, refused.code());
            assertTrue(refused.getMessage().contains("did not advertise the files capability"), refused.getMessage());
        }
        assertFalse(Files.exists(agentHome.resolve("root")), "no root, so nothing to write into");
    }

    /**
     * The pull direction, end to end: the agent declares what the file is, the control plane receives it
     * into its own spool, and only a matching whole-file digest publishes it.
     */
    @Test
    void pullTakesTheFileBackOutOfTheAgentRoot(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.txt"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-pull");
        // The download target sits on the spool's own volume, as it does in production: the publish is a
        // rename, and a rename across volumes is refused rather than silently downgraded to a copy.
        Path destination = Path.of("target", "pull-out", "taken-out", "bin.txt");
        Files.createDirectories(destination.getParent());

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            push(agent.record(), source, "deploy.txt", false);
            pull(agent.record(), "apps", "deploy.txt", destination);
        }

        assertArrayEquals(CONTENT, Files.readAllBytes(destination), "the round trip must not change a byte");
    }

    /**
     * The same call also takes back what an earlier process left on this machine's disk. A published file that
     * never got delivered is the one leak the control plane owned, and the proof that the sweep is wired into
     * the pull — rather than merely available on the spool — only comes from a pull that really ran.
     */
    @Test
    void aPullTakesBackWhatAnInterruptedDownloadLeftBehind(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.txt"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-pull-collector");
        Path destination = Path.of("target", "pull-out", "taken", "bin.txt");
        Files.createDirectories(destination.getParent());
        Path stale = Files.createDirectories(SPOOL.resolve("pulls")).resolve("leftover-from-an-earlier-process");
        Files.write(stale, CONTENT);
        Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(Duration.ofHours(3))));

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            push(agent.record(), source, "deploy.txt", false);
            pull(agent.record(), "apps", "deploy.txt", destination);
        }

        assertFalse(Files.exists(stale), "the pull that just ran also cleared the one that never finished");
    }

    @Test
    void pullRefusesToReadAnythingOutsideTheExposedRoot(@TempDir Path agentHome) throws Exception {
        Path secret = Files.write(agentHome.resolve("secret.txt"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-pull-escape");
        Path destination = agentHome.resolve("taken-out/bin.txt");
        Files.createDirectories(destination.getParent());

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            FileTransferRejectedException refused = assertThrows(
                    FileTransferRejectedException.class,
                    () -> pull(agent.record(), "apps", "../" + secret.getFileName(), destination));
            assertTrue(refused.getMessage().contains(".."), refused.getMessage());
        }
        assertFalse(Files.exists(destination), "a refused pull must leave nothing at the destination");
    }

    @Test
    void aPullForAFileThatIsNotThereIsAnsweredRatherThanHanging(@TempDir Path agentHome) throws Exception {
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-pull-missing");
        Path destination = agentHome.resolve("taken-out/bin.txt");
        Files.createDirectories(destination.getParent());

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            FileTransferRejectedException refused = assertThrows(
                    FileTransferRejectedException.class,
                    () -> pull(agent.record(), "apps", "never-written.txt", destination));
            assertTrue(refused.getMessage().contains("no such file"), refused.getMessage());
        }
        assertFalse(Files.exists(destination));
    }

    /**
     * The use case, not the gateway: the same file crossing the same session, with the audit pair written by
     * the entry point an operator actually reaches. Only this layer can show the two events as consecutive
     * links of a real chain — an in-memory recorder has no sequence to allocate, so it cannot.
     */
    @Test
    void aPushThroughTheUseCaseIsChainedFromStartToFinish(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.txt"), CONTENT);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-use-push");
        String transferId = UUID.randomUUID().toString();

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            Pushed pushed = pushFile.push(
                    operator(),
                    TenantId.STANDALONE,
                    agent.record().id(),
                    new FilePush(transferId, source, "apps", "deploy.txt", sizeOf(source), sha256Of(source), false),
                    Instant.now());
            assertEquals(CONTENT.length, pushed.sizeBytes(), "the size the agent verified is the size we sent");
            assertEquals(transferId, pushed.transferId());
        }

        assertArrayEquals(CONTENT, Files.readAllBytes(root.resolve("deploy.txt")));

        List<AuditChainEntry> events = eventsOf(transferId);
        assertEquals(2, events.size(), "one start and one finish");
        assertEquals(PushFileUseCase.START_ACTION, events.get(0).event().action());
        assertEquals(PushFileUseCase.FINISH_ACTION, events.get(1).event().action());
        assertEquals(events.get(0).seq() + 1, events.get(1).seq(), "nothing was chained between the pair");
        assertEquals(events.get(0).hash(), events.get(1).prevHash());
        assertTrue(
                events.get(1).event().detail().contains("outcome=ok"),
                events.get(1).event().detail());
        assertTrue(
                events.get(1).event().detail().contains("sha256="),
                events.get(1).event().detail());
        assertTrue(
                AuditChain.firstViolation(audit.chainAfter(TenantId.STANDALONE, 0, 500))
                        .isEmpty(),
                "the tenant chain still verifies after a file crossed it");
    }

    /**
     * A refusal by the far end has to reach the chain and not only the caller. This is the case a fake gateway
     * cannot settle: the reason is the agent's own words, arriving over a socket, and the pair still closes.
     */
    @Test
    void anAgentThatRefusesThePathStillClosesItsTrail(@TempDir Path agentHome) throws Exception {
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-use-refuse");
        String transferId = UUID.randomUUID().toString();
        Path destination = agentHome.resolve("taken-out/bin.txt");
        Files.createDirectories(destination.getParent());

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            assertThrows(
                    FileTransferRejectedException.class,
                    () -> pullFile.pull(
                            operator(),
                            TenantId.STANDALONE,
                            agent.record().id(),
                            new FilePull(transferId, "apps", "../secret.txt", destination),
                            Instant.now()));
        }

        List<AuditChainEntry> events = eventsOf(transferId);
        assertEquals(2, events.size(), "a refused pull is not allowed to leave a start with no end");
        assertTrue(
                events.get(1).event().detail().contains("outcome=failed"),
                events.get(1).event().detail());
        assertTrue(
                events.get(1).event().detail().contains("code=INVALID_REQUEST"),
                events.get(1).event().detail());
        assertFalse(Files.exists(destination), "a refused pull leaves nothing behind");
    }

    private List<AuditChainEntry> eventsOf(String transferId) {
        return audit.chainAfter(TenantId.STANDALONE, 0, 500).stream()
                .filter(entry -> entry.event().target().equals("file/" + transferId))
                .toList();
    }

    private static Principal operator() {
        return new Principal("contract-operator", TenantId.STANDALONE, Set.of(Role.OWNER));
    }

    /**
     * The spool is the receiver's own ground, next to nothing the caller cares about: a half-received file
     * must never sit where the published one will be read.
     */
    private void pull(AgentRecord agent, String rootId, String relativePath, Path destination) {
        StandingInLedger ledger = new StandingInLedger();
        new WebSocketFilePullGateway(
                        sessions,
                        new TransferSpool(SPOOL, 1L << 26),
                        new CancelWatch(ledger),
                        new ProgressWatch(ledger),
                        CHUNK_BYTES,
                        Duration.ofMinutes(10),
                        Duration.ofSeconds(30),
                        1L << 26)
                .pull(agent, new FilePull(UUID.randomUUID().toString(), rootId, relativePath, destination));
    }

    private void push(AgentRecord agent, Path source, String relativePath, boolean replaceExisting) throws IOException {
        StandingInLedger ledger = new StandingInLedger();
        new WebSocketFilePushGateway(
                        sessions,
                        new CancelWatch(ledger),
                        new ProgressWatch(ledger),
                        CHUNK_BYTES,
                        Duration.ofMinutes(10))
                .push(
                        agent,
                        new FilePush(
                                UUID.randomUUID().toString(),
                                source,
                                "apps",
                                relativePath,
                                sizeOf(source),
                                sha256Of(source),
                                replaceExisting));
    }

    private Enrolled enroll(String name) {
        Instant now = Instant.now();
        String digest = "pp" + UUID.randomUUID().toString().replace("-", "");
        codes.save(new EnrollmentRecord(digest, TenantId.STANDALONE, name, "operator", now.plusSeconds(300), null));
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        AgentId agentId = register.register(digest, publicKey.toHex(), "1.0.0", now)
                .orElseThrow(() -> new AssertionError("enrollment was refused"));
        AgentRecord record = agents.findById(TenantId.STANDALONE, agentId)
                .orElseThrow(() -> new AssertionError("the agent row vanished"));
        return new Enrolled(record, publicKey, pair.getPrivate());
    }

    private AgentSessionClient connectWithFiles(Enrolled agent, Path agentHome, Path root) {
        return connectWithFiles(agent, agentHome, root, 1L << 20);
    }

    /**
     * The agent's own ceiling is a parameter because one test has to move a file big enough to make the
     * acknowledgement it answers with exceed the container's default inbound buffer — and a test that only
     * needed the refusal would have proved nothing about the frame.
     */
    private AgentSessionClient connectWithFiles(Enrolled agent, Path agentHome, Path root, long agentLimitBytes) {
        AgentFileRoles files =
                AgentFileRoles.open(FileRoots.parse("apps=" + root, agentLimitBytes), agentHome.resolve("agent-data"));
        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        return new AgentSessionClient(endpoint, agent.record().name(), agent.publicKey(), agent.privateKey(), files);
    }

    /**
     * An enrolled agent with its key pair and its row, so a test does not have to thread four values.
     */
    private static long sizeOf(Path source) throws IOException {
        return Files.size(source);
    }

    /**
     * Computed the way any receiver would: the push now carries its own declaration, so a test that builds a
     * request has to measure the bytes rather than let the gateway do it.
     */
    private static OpaqueBytes sha256Of(Path source) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(Files.readAllBytes(source));
            return OpaqueBytes.of(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Enrolled(AgentRecord record, OpaqueBytes publicKey, PrivateKey privateKey) {}
}
