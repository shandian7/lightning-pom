package com.lightningpom.contract;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import com.lightningpom.controlplane.session.WebSocketFileTransfers;
import com.lightningpom.controlplane.transfer.TransferSpool;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePushGateway.FilePush;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.session.SessionPaths;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * What happens when a transfer does not finish: the link dies, the driver has to learn about it, and a second
 * session has to be able to pick the file up where it stopped.
 *
 * <p>The other file tests all end with a completed transfer, which is the easy half. The claims here are the
 * ones a unit test cannot make: that a sender notices a vanished peer without waiting out a reply deadline,
 * that the blocks which did arrive are kept rather than thrown away, and that a resumed transfer ships
 * <em>only</em> the holes — because re-sending everything is not a resume, it is a second upload with extra
 * steps and a longer outage before it finishes.
 *
 * <p>A cancel is the same family with the opposite promise: it is the one interruption that must leave
 * <em>nothing</em> behind, and the one a driver has to learn about in a frame rather than at its deadline.
 * Which is why it lives here, next to the tests that show a kept partial is intentional.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class FileInterruptedTransferContractTest {

    private static final String DATABASE = "target/contract-interrupt-" + UUID.randomUUID() + ".db";

    /**
     * Four KiB blocks over four megabytes: a thousand blocks, so a transfer reliably still has most of its
     * work left when the link is cut, and still costs seconds rather than minutes.
     */
    private static final int CHUNK_BYTES = 4 * 1024;

    private static final int BLOCKS = 1_024;
    private static final byte[] PAYLOAD = payload();

    /** The link is cut once this much has reached the agent's partial, leaving roughly seven eighths to go. */
    private static final int CUT_AFTER_BYTES = 256 * 1024;

    /** Some real program to run after the transfer, so the session's health is proven rather than assumed. */
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");

    /** The gateway waits thirty seconds for one reply. Anything near that means nobody noticed the close. */
    private static final long NOTICEABLE_MILLIS = 15_000;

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
    private PushFileUseCase pushUseCase;

    @Autowired
    private TransferLedger ledger;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private CommandGateway commands;

    /**
     * The claim this slice exists for: a driver is told its peer is gone, rather than inferring it from a
     * deadline. A dropped session that took thirty seconds to notice would still deliver a correct answer,
     * and would occupy a request thread for half a minute doing it.
     */
    @Test
    void aLinkThatDiesMidTransferIsAnsweredAsGoneRatherThanAsSlow(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), PAYLOAD);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-cut");
        String transferId = UUID.randomUUID().toString();

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            long noticed = cutTheLink(client, agent.record(), agentHome, source, "cut.bin", transferId);

            assertTrue(
                    noticed < NOTICEABLE_MILLIS, "the driver took " + noticed + "ms to notice the session had closed");
        }

        assertFalse(Files.exists(root.resolve("cut.bin")), "a transfer that never finished publishes nothing");
        long held = Files.size(partialOf(agentHome, transferId));
        assertTrue(held > 0, "the blocks that arrived are kept, not discarded with the link");
        assertTrue(held < PAYLOAD.length, "the cut happened mid-file");
    }

    /**
     * The resume itself: a second session, the same transfer id, and a file that ends up byte-identical.
     */
    @Test
    void aNewSessionFinishesWhatTheDroppedOneStarted(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), PAYLOAD);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-resume");
        String transferId = UUID.randomUUID().toString();

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            cutTheLink(client, agent.record(), agentHome, source, "resume.bin", transferId);
        }

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            push(agent.record(), source, "resume.bin", transferId);
        }

        assertArrayEquals(
                PAYLOAD,
                Files.readAllBytes(root.resolve("resume.bin")),
                "a resumed transfer has to produce the same file, not almost the same file");
        assertFalse(Files.exists(partialOf(agentHome, transferId)), "a published transfer leaves no partial");
    }

    /**
     * The sharpest test of "only the missing blocks go over the wire": damage a block the agent already
     * acknowledged, then resume. A sender that re-shipped the whole file would quietly repair the damage and
     * report success, so a success here <em>is</em> the failure. The whole-file digest at publish time is the
     * only thing that can see the difference, which is why the design verifies the assembled file rather
     * than trusting the blocks it was handed.
     */
    @Test
    void aResumedTransferDoesNotResendWhatThePeerAlreadyAcked(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), PAYLOAD);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-holes");
        String transferId = UUID.randomUUID().toString();

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            cutTheLink(client, agent.record(), agentHome, source, "holes.bin", transferId);
        }

        poisonAckedBlock(partialOf(agentHome, transferId));

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            FileTransferRejectedException refused = assertThrows(
                    FileTransferRejectedException.class, () -> push(agent.record(), source, "holes.bin", transferId));
            assertTrue(refused.getMessage().toLowerCase().contains("digest"), refused.getMessage());
        }

        assertFalse(
                Files.exists(root.resolve("holes.bin")),
                "a file assembled out of blocks nobody re-sent must not be published");
    }

    /**
     * A cancel is not a dropped link, and the difference is on disk.
     *
     * <p>Every test above keeps the partial, because a resume is coming. Here nobody is resuming: the owner of
     * the transfer said stop, so the agent deletes both the bytes and the sidecar that made a resume possible
     * — and the thread that was shipping learns it in one frame rather than at its reply deadline. The same
     * session then has to carry a whole second transfer, because a cancel that quietly wrecked the send buffer
     * would show up here and nowhere else.
     */
    @Test
    void aCancelStopsTheBytesAndDeletesWhatADroppedLinkWouldHaveKept(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), PAYLOAD);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-cancel");
        String transferId = UUID.randomUUID().toString();

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean reportedSuccess = new AtomicBoolean(true);

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            Thread sender = Thread.ofVirtual().start(() -> {
                try {
                    push(agent.record(), source, "cancelled.bin", transferId);
                } catch (Throwable cancelled) {
                    reportedSuccess.set(false);
                    failure.set(cancelled);
                }
            });

            awaitPartialGrowth(partialOf(agentHome, transferId));
            long beforeCancel = System.nanoTime();
            new WebSocketFileTransfers(sessions).cancel(agent.record(), transferId, "wrong host");
            sender.join(Duration.ofSeconds(30));
            long noticed = Duration.ofNanos(System.nanoTime() - beforeCancel).toMillis();

            assertFalse(reportedSuccess.get(), "the push reported success after it was cancelled");
            FileTransferRejectedException rejected = assertInstanceOf(
                    FileTransferRejectedException.class,
                    failure.get(),
                    "a cancel is an answer, not a lost session: " + failure.get());
            assertEquals(ErrorCode.CANCELLED, rejected.code());
            assertTrue(
                    noticed < NOTICEABLE_MILLIS, "the driver took " + noticed + "ms to wake on a cancel it asked for");

            push(agent.record(), source, "after-cancel.bin", UUID.randomUUID().toString());
            assertArrayEquals(
                    PAYLOAD,
                    Files.readAllBytes(root.resolve("after-cancel.bin")),
                    "the cancel ended one transfer, not the session");
        }

        assertFalse(Files.exists(root.resolve("cancelled.bin")), "a cancelled push publishes nothing");
        assertFalse(
                Files.exists(partialOf(agentHome, transferId)),
                "a cancel deletes the partial that a dropped link would have kept for a resume");
        assertFalse(
                Files.exists(sidecarOf(agentHome, transferId)),
                "and the sidecar with it, because a resume nobody asked for is somebody else's half-file");
    }

    /**
     * Resume reached the way a caller reaches it: through the use case the REST surface calls, carrying the id
     * that surface handed back. Every test above drives the gateway directly, which is the wire without the one
     * thing a production caller has to survive — the ledger's answer to "may this id be resumed". So this is also
     * the only place that proves an <em>ended-with-failure</em> row can be opened again under the same id and
     * finish completed, which is what a resume has to mean in the table for the chain to stay readable.
     */
    @Test
    void theProductionCallerCanFinishAnInterruptedTransferById(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), PAYLOAD);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-resume-caller");
        TenantId tenant = agent.record().tenant();
        String transferId = UUID.randomUUID().toString();
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            Thread sender = Thread.ofVirtual()
                    .start(PermissionContext.legacyTask("contract.fileInterruptedTransfer.push", () -> {
                        try {
                            pushUseCase.push(
                                    caller(tenant),
                                    tenant,
                                    agent.record().id(),
                                    callerRequest(transferId, source, "caller-resume.bin"),
                                    Instant.now());
                        } catch (Throwable dropped) {
                            firstFailure.set(dropped);
                        }
                    }));
            awaitPartialGrowth(partialOf(agentHome, transferId));
            client.close();
            sender.join(Duration.ofSeconds(30));
        }

        assertInstanceOf(AgentUnreachableException.class, firstFailure.get(), String.valueOf(firstFailure.get()));
        assertEquals(
                TransferLedger.State.FAILED,
                ledger.find(tenant, transferId).orElseThrow().state(),
                "an interrupted attempt must be recorded as ended, not left claiming it is still running");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            Pushed finished = pushUseCase.resume(
                    caller(tenant),
                    tenant,
                    agent.record().id(),
                    callerRequest(transferId, source, "caller-resume.bin"),
                    Instant.now());
            assertEquals(PAYLOAD.length, finished.sizeBytes());
        }

        assertArrayEquals(
                PAYLOAD,
                Files.readAllBytes(root.resolve("caller-resume.bin")),
                "the caller's resume has to produce the same file, not almost the same file");
        assertEquals(
                TransferLedger.State.COMPLETED,
                ledger.find(tenant, transferId).orElseThrow().state());

        List<AuditChainEntry> trail = audit.chainAfter(tenant, 0, 500).stream()
                .filter(entry -> ("file/" + transferId).equals(entry.event().target()))
                .toList();
        assertEquals(4, trail.size(), "start and outcome for each of the two attempts: " + trail);
        assertTrue(
                trail.get(2).event().detail().contains("resumed=" + transferId),
                trail.get(2).event().detail());
        assertEquals(PushFileUseCase.FINISH_ACTION, trail.get(3).event().action());
    }

    private static Principal caller(TenantId tenant) {
        return new Principal("sre-caller", tenant, Set.of(Role.OWNER));
    }

    private static FilePush callerRequest(String transferId, Path source, String relativePath) throws IOException {
        return new FilePush(transferId, source, "apps", relativePath, sizeOf(source), sha256Of(source), false);
    }

    /**
     * The case a single instance cannot produce: the operator's cancel was answered by a control plane that
     * holds no socket for this agent, so nothing on this machine told anybody anything — all that happened is
     * that a row was written. What the driver did with it is visible on the customer's disk.
     *
     * <p>Every other cancel here has the canceller and the driver in one process, so none of them can fail in
     * the way that matters for a cluster. The instruction is on the row <em>before</em> the transfer starts,
     * which is what makes this a test rather than a race: the driver reads at the first step it waits on, and
     * nothing depends on how fast a loopback push happens to be.
     */
    @Test
    void anInstructionLeftByAnotherInstanceStopsTheDriverAndReachesTheCustomerDisk(@TempDir Path agentHome)
            throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), PAYLOAD);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-sibling-cancel");
        String transferId = UUID.randomUUID().toString();

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean reportedSuccess = new AtomicBoolean(true);

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            Thread sender = Thread.ofVirtual().start(() -> {
                try {
                    push(
                            agent.record(),
                            source,
                            "sibling.bin",
                            transferId,
                            new CancelWatch(new StandingInLedger("another control plane was asked")));
                } catch (Throwable cancelled) {
                    reportedSuccess.set(false);
                    failure.set(cancelled);
                }
            });

            sender.join(Duration.ofSeconds(30));

            assertFalse(reportedSuccess.get(), "the driver shipped a transfer somebody had given up on");
            FileTransferRejectedException rejected =
                    assertInstanceOf(FileTransferRejectedException.class, failure.get(), String.valueOf(failure.get()));
            assertEquals(ErrorCode.CANCELLED, rejected.code());
            assertEquals(
                    "another control plane was asked",
                    failure.get().getMessage(),
                    "the sibling's own words are what the caller hears, not a timeout invented here");

            push(agent.record(), source, "after-sibling.bin", UUID.randomUUID().toString());
            assertArrayEquals(
                    PAYLOAD,
                    Files.readAllBytes(root.resolve("after-sibling.bin")),
                    "the instruction stopped one transfer, not the session");
        }

        assertFalse(Files.exists(root.resolve("sibling.bin")), "a transfer somebody stopped publishes nothing");
        assertFalse(
                Files.exists(partialOf(agentHome, transferId)),
                "the decision reached the machine: the partial a dropped link would keep is not there");
        assertFalse(
                Files.exists(sidecarOf(agentHome, transferId)),
                "and the sidecar that made resuming possible went with it");
    }

    /**
     * The other direction, where the half-received file is the platform's own: the bytes sit in the control
     * plane's spool, so this is the case where the machine running the product has to come out clean. The
     * agent's file is only ever read, and a transfer somebody gave up on must not have touched it.
     */
    @Test
    void aCancelOfAPullTakesBackTheSpoolAndLeavesTheAgentsFileAlone(@TempDir Path agentHome) throws Exception {
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Files.write(root.resolve("big.log"), PAYLOAD);
        Path spool = agentHome.resolve("control-plane-spool");
        Path destination = spool.resolve("pulled.bin");
        Enrolled agent = enroll("web-cancel-pull");
        String transferId = UUID.randomUUID().toString();

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean reportedSuccess = new AtomicBoolean(true);

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            Thread receiver = Thread.ofVirtual().start(() -> {
                try {
                    pull(agent.record(), spool, "big.log", destination, transferId);
                } catch (Throwable cancelled) {
                    reportedSuccess.set(false);
                    failure.set(cancelled);
                }
            });

            awaitPartialGrowth(spool.resolve(transferId + ".partial"));
            long beforeCancel = System.nanoTime();
            new WebSocketFileTransfers(sessions).cancel(agent.record(), transferId, "not this one");
            receiver.join(Duration.ofSeconds(30));
            long noticed = Duration.ofNanos(System.nanoTime() - beforeCancel).toMillis();

            assertFalse(reportedSuccess.get(), "the pull reported success after it was cancelled");
            FileTransferRejectedException rejected =
                    assertInstanceOf(FileTransferRejectedException.class, failure.get(), String.valueOf(failure.get()));
            assertEquals(ErrorCode.CANCELLED, rejected.code());
            assertTrue(
                    noticed < NOTICEABLE_MILLIS,
                    "the receiver took " + noticed + "ms to wake on a cancel it asked for");
        }

        assertFalse(Files.exists(destination), "a cancelled pull publishes nothing at its destination");
        assertFalse(
                Files.exists(spool.resolve(transferId + ".partial")),
                "and leaves no half-file behind in the control plane's own spool");
        assertEquals(
                PAYLOAD.length,
                Files.size(root.resolve("big.log")),
                "reading a file for a pull that was cancelled leaves the file alone");
    }

    /**
     * A thousand blocks through one session is the shape that overflowed the send queue and left the session
     * connected but deaf. The file is the point, but the assertion is about what happens after it: a command
     * still has to reach the agent and come back.
     */
    @Test
    void asessionSurvivesAthousandBlockPushAndStillTakesCommands(@TempDir Path agentHome) throws Exception {
        Path source = Files.write(agentHome.resolve("source.bin"), PAYLOAD);
        Path root = Files.createDirectories(agentHome.resolve("root"));
        Enrolled agent = enroll("web-window");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            push(agent.record(), source, "whole.bin", UUID.randomUUID().toString());

            assertEquals(PAYLOAD.length, Files.size(root.resolve("whole.bin")));
            assertArrayEquals(PAYLOAD, Files.readAllBytes(root.resolve("whole.bin")));

            CommandResult result = commands.dispatch(
                    agent.record(),
                    new CommandExecutionSpec(
                            "c-" + UUID.randomUUID(),
                            List.of(JAVA_BINARY, "-version"),
                            null,
                            null,
                            10_000,
                            Map.of(),
                            List.of(),
                            null));
            assertEquals(0, result.exitCode(), "the session was still reliable enough to run a command");
        }
    }

    /**
     * Runs a push on its own thread, waits until the agent has really written part of the file, then closes
     * the peer underneath it. Returns how long the driver took to notice.
     *
     * <p>The wait is on the partial's size rather than on a sleep, so the cut lands mid-transfer on a fast
     * machine and on a slow one, and does not depend on a guess about how long a thousand frames take.
     */
    private long cutTheLink(
            AgentSessionClient client,
            AgentRecord agent,
            Path agentHome,
            Path source,
            String relativePath,
            String transferId)
            throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean reportedSuccess = new AtomicBoolean(true);

        Thread sender = Thread.ofVirtual().start(() -> {
            try {
                push(agent, source, relativePath, transferId);
            } catch (Throwable interrupted) {
                reportedSuccess.set(false);
                failure.set(interrupted);
            }
        });

        awaitPartialGrowth(partialOf(agentHome, transferId));
        long beforeClose = System.nanoTime();
        client.close();
        sender.join(Duration.ofSeconds(30));

        assertFalse(reportedSuccess.get(), "the push reported success after its link was cut");
        assertInstanceOf(
                AgentUnreachableException.class,
                failure.get(),
                "a cut link is the machine being gone, not the machine being slow");
        return Duration.ofNanos(System.nanoTime() - beforeClose).toMillis();
    }

    private void awaitPartialGrowth(Path partial) throws Exception {
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(20))
                .alias("the transfer wrote " + CUT_AFTER_BYTES + " bytes to " + partial)
                .until(() -> Files.exists(partial) && Files.size(partial) >= CUT_AFTER_BYTES);
    }

    private void push(AgentRecord agent, Path source, String relativePath, String transferId) throws IOException {
        push(agent, source, relativePath, transferId, new CancelWatch(new StandingInLedger()));
    }

    /**
     * The watch is a parameter because one test has to hand the driver an instruction it never wrote itself,
     * which is the whole shape of a cancel that landed on a different control-plane instance.
     */
    private void push(AgentRecord agent, Path source, String relativePath, String transferId, CancelWatch cancels)
            throws IOException {
        new WebSocketFilePushGateway(
                        sessions,
                        cancels,
                        new ProgressWatch(new StandingInLedger()),
                        CHUNK_BYTES,
                        Duration.ofMinutes(10))
                .push(
                        agent,
                        new FilePush(
                                transferId, source, "apps", relativePath, sizeOf(source), sha256Of(source), false));
    }

    /**
     * The spool directory is a parameter because the pull writes into it: a cancel has to be able to leave
     * nothing behind, and "nothing" is only checkable when the test owns the directory.
     */
    private void pull(AgentRecord agent, Path spool, String relativePath, Path destination, String transferId) {
        StandingInLedger ledger = new StandingInLedger();
        new WebSocketFilePullGateway(
                        sessions,
                        new TransferSpool(spool, 1L << 26),
                        new CancelWatch(ledger),
                        new ProgressWatch(ledger),
                        CHUNK_BYTES,
                        Duration.ofMinutes(10),
                        Duration.ofSeconds(30),
                        1L << 26)
                .pull(agent, new FilePull(transferId, "apps", relativePath, destination));
    }

    private static Path partialOf(Path agentHome, String transferId) {
        return PartialTransfer.workspaceUnder(agentHome.resolve("agent-data")).resolve(transferId + ".partial");
    }

    private static Path sidecarOf(Path agentHome, String transferId) {
        return PartialTransfer.workspaceUnder(agentHome.resolve("agent-data")).resolve(transferId + ".meta");
    }

    /**
     * Overwrites the first byte of a block the agent already acknowledged, in place, the way a bit flip below
     * the filesystem would. Nothing in the protocol can see it: that block's own digest was verified when it
     * arrived, so only the whole-file digest at publish time is left to catch it.
     */
    private static void poisonAckedBlock(Path partial) throws Exception {
        try (FileChannel channel = FileChannel.open(partial, StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.wrap(new byte[] {(byte) 0xff}), 0);
        }
    }

    private Enrolled enroll(String name) {
        Instant now = Instant.now();
        String digest = "pp" + UUID.randomUUID().toString().replace("-", "");
        codes.save(new EnrollmentRecord(digest, TenantId.STANDALONE, name, "operator", now.plusSeconds(600), null));
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        AgentId agentId = register.register(digest, publicKey.toHex(), "1.0.0", now)
                .orElseThrow(() -> new AssertionError("enrollment was refused"));
        AgentRecord record = agents.findById(TenantId.STANDALONE, agentId)
                .orElseThrow(() -> new AssertionError("the agent row vanished"));
        return new Enrolled(record, publicKey, pair.getPrivate());
    }

    private AgentSessionClient connectWithFiles(Enrolled agent, Path agentHome, Path root) {
        AgentFileRoles files =
                AgentFileRoles.open(FileRoots.parse("apps=" + root, 1L << 26), agentHome.resolve("agent-data"));
        URI endpoint = URI.create("ws://localhost:" + port + SessionPaths.AGENT_SESSION);
        return new AgentSessionClient(
                endpoint,
                agent.record().name(),
                agent.publicKey(),
                agent.privateKey(),
                files,
                ExecRootFixture.enforcing());
    }

    private static byte[] payload() {
        byte[] bytes = new byte[BLOCKS * CHUNK_BYTES];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (i * 31 + 7);
        }
        return bytes;
    }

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
