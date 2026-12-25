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
package com.lightningpom.contract.cluster;

import static com.lightningpom.core.port.FilePullGateway.FilePull;
import static com.lightningpom.core.port.FilePushGateway.FilePush;
import static com.lightningpom.core.port.FilePushGateway.Pushed;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.agent.exec.ExecRoots;
import com.lightningpom.agent.exec.ExecutionEnvironment;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.contract.StandingInLedger;
import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.CancelWatch;
import com.lightningpom.gateway.controlplane.session.TransferSpool;
import com.lightningpom.gateway.controlplane.session.WebSocketFilePullGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFilePushGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFileTransfers;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.platform.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.platform.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.session.SessionPaths;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What happens when a transfer does not finish, on the real multi-service cluster: the link dies, the gateway
 * driver notices, and a second session picks the file up where it stopped.
 *
 * <p>Replaces the single-context suite. Enrollment, the transfer route and the production caller now live in
 * different processes than the gateway that holds the agent socket: the driver seams here are the gateway's own
 * beans (the narrow seam for a protocol that must misbehave), while the production caller test goes through
 * asset-operations' push use case and the shared table.
 */
@Tag("standalone-delivery")
class FileInterruptedTransferClusterIT {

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
            new WebSocketFileTransfers(sessions()).cancel(agent.record(), transferId, "wrong host");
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
                            ClusterHolder.pushUseCase.push(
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
                ClusterHolder.ledger.find(tenant, transferId).orElseThrow().state(),
                "an interrupted attempt must be recorded as ended, not left claiming it is still running");

        try (AgentSessionClient client = connectWithFiles(agent, agentHome, root)) {
            client.connect(Duration.ofSeconds(15));
            Pushed finished = ClusterHolder.pushUseCase.resume(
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
                ClusterHolder.ledger.find(tenant, transferId).orElseThrow().state());

        List<AuditChainEntry> trail = ClusterHolder.audit.chainAfter(tenant, 0, 500).stream()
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
            new WebSocketFileTransfers(sessions()).cancel(agent.record(), transferId, "not this one");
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

            ConsoleClient console = signIn();
            HttpResponse<String> started = console.post(
                    "/api/v1/agents/" + agent.record().id() + "/commands",
                    "{\"argv\":[\"" + JAVA_BINARY + "\",\"-version\"],\"timeoutMillis\":10000,"
                            + "\"environment\":{},\"rootId\":\"work\",\"relativePath\":\".\"}");
            assertEquals(202, started.statusCode(), started.body());
            String runId = ConsoleClient.field(started.body(), "runId");
            Map<String, Object> outcome = awaitRun(console, agent.record().id().toString(), runId);
            assertEquals("SUCCEEDED", outcome.get("status"), "the session was not reliable enough to run a command");
            assertEquals(0, ((Number) outcome.get("exitCode")).intValue());
        }
    }

    private static Map<String, Object> awaitRun(ConsoleClient console, String agentId, String runId) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object>[] last = new Map[1];
        await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(200))
                .alias("the dispatched command reaches a terminal state")
                .until(() -> {
                    HttpResponse<String> polled = console.get("/api/v1/agents/" + agentId + "/commands/runs/" + runId);
                    assertEquals(200, polled.statusCode(), polled.body());
                    last[0] = JsonPath.read(polled.body(), "$");
                    String status = String.valueOf(last[0].get("status"));
                    return !"QUEUED".equals(status) && !"RUNNING".equals(status);
                });
        return last[0];
    }

    /**
     * Runs a push on its own thread, waits until the agent has really written part of the file, then closes
     * the peer underneath it. Returns how long the driver took to notice.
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

    private void push(AgentRecord agent, Path source, String relativePath, String transferId, CancelWatch cancels)
            throws IOException {
        new WebSocketFilePushGateway(
                        sessions(),
                        cancels,
                        new ProgressWatch(new StandingInLedger()),
                        CHUNK_BYTES,
                        Duration.ofMinutes(10))
                .push(
                        agent,
                        new FilePush(
                                transferId, source, "apps", relativePath, sizeOf(source), sha256Of(source), false));
    }

    private void pull(AgentRecord agent, Path spool, String relativePath, Path destination, String transferId) {
        StandingInLedger ledger = new StandingInLedger();
        new WebSocketFilePullGateway(
                        sessions(),
                        new TransferSpool(spool),
                        new CancelWatch(ledger),
                        new ProgressWatch(ledger),
                        CHUNK_BYTES,
                        Duration.ofMinutes(10),
                        Duration.ofSeconds(30),
                        1L << 26)
                .pull(agent, new FilePull(transferId, "apps", relativePath, destination));
    }

    private static AgentSessionHandler sessions() {
        return ClusterHolder.sessions;
    }

    private static Path partialOf(Path agentHome, String transferId) {
        return PartialTransfer.workspaceUnder(agentHome.resolve("agent-data")).resolve(transferId + ".partial");
    }

    private static Path sidecarOf(Path agentHome, String transferId) {
        return PartialTransfer.workspaceUnder(agentHome.resolve("agent-data")).resolve(transferId + ".meta");
    }

    private static void poisonAckedBlock(Path partial) throws Exception {
        try (FileChannel channel = FileChannel.open(partial, StandardOpenOption.WRITE)) {
            channel.write(ByteBuffer.wrap(new byte[] {(byte) 0xff}), 0);
        }
    }

    private static ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(ClusterHolder.edge);
        assertEquals(
                200, client.signIn(ClusterHolder.LOGIN, ClusterHolder.PASSWORD).statusCode());
        return client;
    }

    private Enrolled enroll(String name) throws Exception {
        ConsoleClient console = signIn();
        HttpResponse<String> minted =
                console.post("/api/v1/enrollment-codes", "{\"agentName\":\"" + name + "\",\"ttlSeconds\":600}");
        assertEquals(201, minted.statusCode(), minted.body());
        String secret = ConsoleClient.field(minted.body(), "code");

        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        HttpResponse<String> enrollment = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(ClusterHolder.edge + SessionPaths.AGENT_ENROLLMENT))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"" + secret
                                        + "\",\"publicKey\":\"" + publicKey.toHex() + "\",\"agentVersion\":\"1.0.0\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(201, enrollment.statusCode(), enrollment.body());
        String id = JsonPath.read(enrollment.body(), "$.agentId");
        String tenant = ClusterHolder.tenantOf(id);
        AgentRecord record = ClusterHolder.gatewayAgents
                .findById(TenantId.parse(tenant), AgentId.parse(id))
                .orElseThrow(() -> new AssertionError("the agent row vanished"));
        return new Enrolled(record, publicKey, pair.getPrivate());
    }

    private AgentSessionClient connectWithFiles(Enrolled agent, Path agentHome, Path root) throws IOException {
        AgentFileRoles files =
                AgentFileRoles.open(FileRoots.parse("apps=" + root, 1L << 26), agentHome.resolve("agent-data"));
        Path execRoot = Files.createDirectories(agentHome.resolve("work"));
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + execRoot), ExecutionEnvironment.baseline());
        URI endpoint = URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);
        return new AgentSessionClient(
                endpoint, agent.record().name(), agent.publicKey(), agent.privateKey(), files, policy);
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

    @TestConfiguration(proxyBeanMethods = false)
    static class SharedCommandState {

        @Bean
        RunningCommandStore runningCommandStore(JdbcTemplate jdbc) {
            return new JdbcRunningCommandStore(jdbc);
        }

        @Bean
        CommandAbortStore commandAbortStore(JdbcTemplate jdbc) {
            return new JdbcCommandAbortStore(jdbc);
        }
    }

    static final class ClusterHolder {

        static final String LOGIN = "cluster-owner";
        static final String PASSWORD = "cluster-secret-1";
        static final ServiceCluster cluster;
        static final String edge;
        static final int gatewayPort;
        static final AgentSessionHandler sessions;
        static final AgentStore gatewayAgents;
        static final PushFileUseCase pushUseCase;
        static final TransferLedger ledger;
        static final AuditRecorder audit;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve("access-gateway", "identity-access", "asset-operations", "pipeline-build");
                cluster.start(
                        "access-gateway", AccessGatewayApplication.class, new Class<?>[] {SharedCommandState.class});
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start(
                        "asset-operations", AssetOperationsApplication.class, new Class<?>[] {SharedCommandState.class
                        });
                cluster.start("pipeline-build", PipelineBuildApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the interrupted transfer contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            gatewayPort = Integer.parseInt(edge.substring(edge.lastIndexOf(':') + 1));
            sessions = cluster.context("access-gateway").getBean(AgentSessionHandler.class);
            gatewayAgents = cluster.context("access-gateway").getBean(AgentStore.class);
            pushUseCase = cluster.context("asset-operations").getBean(PushFileUseCase.class);
            ledger = cluster.context("asset-operations").getBean(TransferLedger.class);
            audit = cluster.context("asset-operations").getBean(AuditRecorder.class);
            Runtime.getRuntime()
                    .addShutdownHook(new Thread(cluster::close, "interrupted-transfer-contract-cluster-shutdown"));
        }

        static String tenantOf(String agentId) {
            try (java.sql.Connection connection =
                            java.sql.DriverManager.getConnection("jdbc:sqlite:" + cluster.database());
                    java.sql.PreparedStatement query =
                            connection.prepareStatement("SELECT tenant_id FROM agent WHERE id = ?")) {
                query.setString(1, agentId);
                try (java.sql.ResultSet rows = query.executeQuery()) {
                    if (!rows.next()) {
                        throw new AssertionError("no agent row for " + agentId);
                    }
                    return rows.getString(1);
                }
            } catch (java.sql.SQLException failed) {
                throw new IllegalStateException("could not read the agent row", failed);
            }
        }
    }
}
