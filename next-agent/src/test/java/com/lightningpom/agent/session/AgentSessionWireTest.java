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
package com.lightningpom.agent.session;

import static com.lightningpom.protocol.DockerContainersResult.Container;
import static com.lightningpom.protocol.DockerImagesResult.Image;
import static com.lightningpom.protocol.DockerNetworksResult.Network;
import static com.lightningpom.protocol.DockerVolumesResult.Volume;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.StageActivityKind;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.Test;

/**
 * Drives the session client against a socket this process owns, frame by frame, for the deliveries
 * the real control plane would never order that way. The end-to-end contract lives in
 * next-contract-tests; what needs its own proof here is the frame plumbing around a reconnect:
 * fragments that span socket writes, and bytes that arrive from a socket the session replaced.
 */
class AgentSessionWireTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final Duration OPEN_TIMEOUT = Duration.ofSeconds(5);

    @Test
    void stageActivityAndItsAcknowledgementSurviveTheWireRoundTrip() {
        String runId = "3f2b8c1e-9d4a-4e7f-8a1b-2c3d4e5f6a7b";
        String stageRunId = "7a1b2c3d-4e5f-4a6b-8c9d-0e1f2a3b4c5d";
        StageActivity report = new StageActivity(
                "wire-activity",
                List.of(new StageActivityEntry(StageActivityKind.BUILD, runId, runId, stageRunId, 2, "wire-token")));

        DecodedFrame decodedReport = CODEC.decode(frame(MsgType.STAGE_ACTIVITY, 1, report));
        assertEquals(89, decodedReport.type().code());
        assertEquals(report, CODEC.body(decodedReport, StageActivity.class));

        StageActivityAck ack = new StageActivityAck("wire-activity", 1, 1, false, List.of(stageRunId));
        DecodedFrame decodedAck = CODEC.decode(frame(MsgType.STAGE_ACTIVITY_ACK, 2, ack));
        assertEquals(90, decodedAck.type().code());
        assertEquals(ack, CODEC.body(decodedAck, StageActivityAck.class));
    }

    @Test
    void aChallengeSplitAcrossTwoSocketWritesIsAssembledAndAnswered() throws Exception {
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(), "wire-1", Ed25519.encode(pair.getPublic()), pair.getPrivate())) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    conn.sendText(
                            frame(MsgType.HELLO_ACK, 1, new HelloAck(ProtocolVersion.CURRENT, "s-1", "cred-1", 1_000)),
                            true);
                    assertEquals("s-1", opening.get(5, TimeUnit.SECONDS).sessionId());

                    Challenge challenge =
                            new Challenge("s-1", nonce("first"), Instant.now().getEpochSecond() + 60);
                    String whole = frame(MsgType.CHALLENGE, 2, challenge);
                    conn.sendText(whole.substring(0, 4), false);
                    conn.sendText(whole.substring(4), true);

                    ChallengeAnswer answer = readAnswer(conn);
                    assertTrue(
                            Ed25519.verify(
                                    Ed25519.encode(pair.getPublic()),
                                    answer.signature(),
                                    Ed25519.signingInput("s-1", challenge.nonce())),
                            "the answer must sign the challenge that was split across the two writes");
                }
            }
        }
    }

    /**
     * Protocol 2.0 removed the absolute-path dispatch frame. A peer from before that cut still sends code 6, and
     * this machine must not run it: the code is unknown, so the frame dies at decode and the session survives to
     * answer a challenge. Honouring it would mean keeping a directory shape the protocol no longer has.
     */
    @Test
    void aDispatchCodeFromBeforeTheAbsolutePathFrameWasRemovedIsIgnoredNotRun() throws Exception {
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(), "wire-removed", Ed25519.encode(pair.getPublic()), pair.getPrivate())) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    conn.sendText(
                            frame(MsgType.HELLO_ACK, 1, new HelloAck(ProtocolVersion.CURRENT, "s-9", "cred-1", 1_000)),
                            true);
                    assertEquals("s-9", opening.get(5, TimeUnit.SECONDS).sessionId());

                    conn.sendText("""
                            {"major":2,"minor":0,"type":6,"seq":2,"issuedAt":%d,
                             "body":{"commandId":"legacy-6","argv":["/bin/echo","hi"],
                             "workingDirectory":null,"timeoutMillis":5000}}""".formatted(Instant.now().getEpochSecond()), true);

                    Challenge present =
                            new Challenge("s-9", nonce("present"), Instant.now().getEpochSecond() + 60);
                    conn.sendText(frame(MsgType.CHALLENGE, 3, present), true);
                    assertEquals(
                            "s-9",
                            readAnswer(conn).sessionId(),
                            "the session survived the removed dispatch code instead of running it");
                }
            }
        }
    }

    @Test
    void aFrameOwedByASupersededSocketGetsNoAnswerOnTheSessionThatReplacedIt() throws Exception {
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(), "wire-2", Ed25519.encode(pair.getPublic()), pair.getPrivate())) {

                Future<LoopbackWebSocket.Connection> firstDial = dial.submit(server::accept);
                Future<HelloAck> firstOpening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection stale = firstDial.get(5, TimeUnit.SECONDS)) {
                    stale.sendText(
                            frame(MsgType.HELLO_ACK, 1, new HelloAck(ProtocolVersion.CURRENT, "s-1", "cred-1", 1_000)),
                            true);
                    assertEquals("s-1", firstOpening.get(5, TimeUnit.SECONDS).sessionId());

                    // Reconnect while that listener is still live. Without the identity fence the
                    // stale socket's input still reaches handle(), and send() would answer it on
                    // whichever socket is current now — an answer for a session that is over.
                    Future<LoopbackWebSocket.Connection> secondDial = dial.submit(server::accept);
                    Future<HelloAck> secondOpening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                    try (LoopbackWebSocket.Connection fresh = secondDial.get(5, TimeUnit.SECONDS)) {
                        fresh.sendText(
                                frame(
                                        MsgType.HELLO_ACK,
                                        3,
                                        new HelloAck(ProtocolVersion.CURRENT, "s-2", "cred-1", 1_000)),
                                true);
                        assertEquals(
                                "s-2", secondOpening.get(5, TimeUnit.SECONDS).sessionId());

                        Challenge abandoned = new Challenge(
                                "s-1", nonce("abandoned"), Instant.now().getEpochSecond() + 60);
                        stale.sendText(frame(MsgType.CHALLENGE, 2, abandoned), true);
                        Challenge present = new Challenge(
                                "s-2", nonce("present"), Instant.now().getEpochSecond() + 60);
                        fresh.sendText(frame(MsgType.CHALLENGE, 4, present), true);

                        // Delivery order across two TCP connections is not ours to choose, so the
                        // judge is not which answer lands first but which sessions ever get one.
                        List<String> answered = new ArrayList<>();
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                        while (System.nanoTime() < deadline) {
                            String payload;
                            try {
                                payload = fresh.receiveText(250);
                            } catch (SocketTimeoutException e) {
                                continue;
                            }
                            if (payload == null) {
                                continue;
                            }
                            DecodedFrame decoded = CODEC.decode(payload);
                            if (decoded.type() == MsgType.CHALLENGE_ANSWER) {
                                answered.add(CODEC.body(decoded, ChallengeAnswer.class)
                                        .sessionId());
                            }
                        }
                        assertTrue(answered.contains("s-2"), "the live session's challenge was answered");
                        assertTrue(
                                !answered.contains("s-1"),
                                "the superseded session's challenge was never answered, got answers for " + answered);
                    }
                }
            }
        }
    }

    /**
     * The reconcile half is advertised exactly when this agent can receive files: the control plane
     * gates its heartbeat reconcile on the capability, so an agent that forgot to announce it would publish
     * files whose rows nobody ever closes, and an agent with no roots must not promise a report it cannot send.
     */
    @Test
    void theHelloAdvertisesTransferReconcileExactlyWhenFilesAreOn() throws Exception {
        Path dir = Files.createTempDirectory("t158-caps");
        Path root = Files.createDirectories(dir.resolve("apps"));
        AgentFileRoles offered =
                AgentFileRoles.open(FileRoots.parse("apps=" + root, FileRoots.DEFAULT_MAX_FILE_BYTES), dir);

        assertTrue(
                helloCapabilities(offered).contains("transfer-reconcile"),
                "a file-capable agent must advertise transfer-reconcile, or its published transfers are never"
                        + " reconciled and the delivered orphan keeps reading as stalled");
        assertFalse(
                helloCapabilities(AgentFileRoles.disabled()).contains("transfer-reconcile"),
                "an agent with no roots publishes nothing, so it must not advertise the reconcile half either");
    }

    /**
     * The docker capability is a statement about the probe, not about the jar: an agent on a machine with
     * Docker must say so before anything is asked of it, and one without must not pretend.
     */
    private static final DockerDaemon ENGINE = new DockerDaemon() {
        @Override
        public DockerDaemon.Version version() {
            return new DockerDaemon.Version("1.45", "27.0.3", "linux", "aarch64");
        }

        @Override
        public List<Container> containers() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<Image> images() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<Network> networks() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<Volume> volumes() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void perform(DockerContainerAction action, String containerId, boolean force) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void pullImage(
                String image,
                String registryHost,
                DockerRegistryCredentials credentials,
                Consumer<DockerDaemon.Progress> progress,
                BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void removeImage(String image, boolean force) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void logs(
                String containerId,
                int tail,
                boolean follow,
                Consumer<DockerDaemon.LogChunk> chunks,
                BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public DockerDaemon.ExecSession exec(
                String containerId,
                String user,
                List<String> command,
                Consumer<DockerDaemon.ExecOutput> output,
                IntConsumer exit,
                BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }
    };

    @Test
    void theHelloAdvertisesDockerExactlyWhenTheStartupProbeReachedTheEngine() throws Exception {
        assertTrue(
                helloCapabilities(AgentFileRoles.disabled(), ENGINE).contains("docker"),
                "a probed engine must be advertised, or the control plane will not send it any docker request");
        assertFalse(
                helloCapabilities(AgentFileRoles.disabled(), null).contains("docker"),
                "an agent that never reached an engine must not advertise one; the rejection has to happen"
                        + " before a request is sent, not after it fails");
    }

    /**
     * The two callbacks that end a session belong to the attempt that opened it. A superseded socket closing
     * late must not complete the live session's end: the daemon waits on that, so it would tear down a healthy
     * session and log "session ended; reconnecting" for a socket nobody is using.
     */
    @Test
    void aSupersededSocketClosingDoesNotEndTheSessionThatReplacedIt() throws Exception {
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(), "wire-end", Ed25519.encode(pair.getPublic()), pair.getPrivate())) {
                Future<LoopbackWebSocket.Connection> firstDial = dial.submit(server::accept);
                Future<HelloAck> firstOpening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection stale = firstDial.get(5, TimeUnit.SECONDS)) {
                    stale.sendText(
                            frame(MsgType.HELLO_ACK, 1, new HelloAck(ProtocolVersion.CURRENT, "s-1", "cred-1", 1_000)),
                            true);
                    assertEquals("s-1", firstOpening.get(5, TimeUnit.SECONDS).sessionId());

                    Future<LoopbackWebSocket.Connection> secondDial = dial.submit(server::accept);
                    Future<HelloAck> secondOpening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                    try (LoopbackWebSocket.Connection fresh = secondDial.get(5, TimeUnit.SECONDS)) {
                        fresh.sendText(
                                frame(
                                        MsgType.HELLO_ACK,
                                        3,
                                        new HelloAck(ProtocolVersion.CURRENT, "s-2", "cred-1", 1_000)),
                                true);
                        assertEquals(
                                "s-2", secondOpening.get(5, TimeUnit.SECONDS).sessionId());

                        Future<?> ended = dial.submit(client::awaitSessionEnd);
                        stale.close();
                        assertThrows(
                                TimeoutException.class,
                                () -> ended.get(1, TimeUnit.SECONDS),
                                "the live session must not end because a socket it replaced closed");

                        fresh.sendText(
                                frame(
                                        MsgType.CHALLENGE,
                                        4,
                                        new Challenge(
                                                "s-2",
                                                nonce("live"),
                                                Instant.now().getEpochSecond() + 60)),
                                true);
                        assertEquals(
                                "s-2",
                                readAnswer(fresh).sessionId(),
                                "the live session still answers its own challenge");
                    }
                }
            }
        }
    }

    /**
     * A notice sink is a log call, not a transport failure. Once the control plane has acknowledged the
     * session, a sink that throws must not be read as "the handshake failed": that discards a live session
     * and dials again. Three refusals come first because the notice only speaks after a run of failures, and
     * a sink that was never called would prove nothing.
     */
    @Test
    void aThrowingRecoverySinkDoesNotDiscardAnAcknowledgedSession() throws Exception {
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            List<String> warnings = new ArrayList<>();
            ReconnectPolicy policy = new ReconnectPolicy(Duration.ofMillis(5), Duration.ofMillis(20), 0, new Random(7));
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-sink",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    warnings::add,
                    message -> {
                        throw new IllegalStateException("the recovery log sink is broken");
                    })) {
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT, 6, policy));
                for (int refusal = 0; refusal < 3; refusal++) {
                    try (LoopbackWebSocket.Connection conn = server.accept()) {
                        conn.receiveText(5_000);
                    }
                }
                try (LoopbackWebSocket.Connection conn = server.accept()) {
                    conn.receiveText(5_000);
                    conn.sendText(
                            frame(MsgType.HELLO_ACK, 1, new HelloAck(ProtocolVersion.CURRENT, "s-1", "cred-1", 1_000)),
                            true);
                    assertEquals(
                            "s-1",
                            opening.get(5, TimeUnit.SECONDS).sessionId(),
                            "the acknowledged session survives a broken log sink");
                }
            }
            assertTrue(!warnings.isEmpty(), "the run of failures really was reported before the recovery");
            assertEquals(
                    1,
                    warnings.size(),
                    "one report for the run of three refusals, and no further dial after the acknowledgement");
        }
    }

    private static List<String> helloCapabilities(AgentFileRoles files) throws Exception {
        return helloCapabilities(files, null);
    }

    private static List<String> helloCapabilities(AgentFileRoles files, DockerDaemon docker) throws Exception {
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-caps",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    files,
                    docker)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    Hello hello = CODEC.body(CODEC.decode(conn.receiveText(5_000)), Hello.class);
                    opening.cancel(true);
                    return hello.capabilities();
                }
            }
        }
    }

    /**
     * Waits for the client's CHALLENGE_ANSWER, skipping whatever it said first (the HELLO), and fails
     * with a clear name when the deadline passes so a missing answer reads as one, not as a hang.
     */
    private static ChallengeAnswer readAnswer(LoopbackWebSocket.Connection conn) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            String payload;
            try {
                payload = conn.receiveText(250);
            } catch (SocketTimeoutException e) {
                continue;
            }
            if (payload == null) {
                continue;
            }
            DecodedFrame decoded = CODEC.decode(payload);
            if (decoded.type() == MsgType.CHALLENGE_ANSWER) {
                return CODEC.body(decoded, ChallengeAnswer.class);
            }
        }
        throw new AssertionError("no CHALLENGE_ANSWER arrived within 5s");
    }

    private static String frame(MsgType type, long seq, Object body) {
        return CODEC.encode(ProtocolVersion.CURRENT, type, seq, Instant.now(), body);
    }

    private static OpaqueBytes nonce(String name) {
        return OpaqueBytes.of(name.getBytes(StandardCharsets.UTF_8));
    }
}
