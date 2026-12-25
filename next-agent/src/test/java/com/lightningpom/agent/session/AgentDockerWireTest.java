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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.exception.NotFoundException;
import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerFailure;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerListRequest;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullAuth;
import com.lightningpom.protocol.DockerPullCancel;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullRequest;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.DockerResource;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;

/**
 * The agent half of the Docker read face, driven frame by frame against a socket this process owns.
 *
 * <p>What needs its own proof here is the part the HTTP test cannot see: the request id survives the round
 * trip, the answer is built off the socket thread, and a failing engine becomes a failure frame instead of an
 * ERROR frame (which the control plane would read as a protocol violation and close the session over).
 */
class AgentDockerWireTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final Duration OPEN_TIMEOUT = Duration.ofSeconds(5);

    @Test
    void aRequestIsAnsweredWithTheEnginesRowsAndTheSameRequestId() throws Exception {
        DockerDaemon engine = new Engine(
                List.of(new DockerContainersResult.Container("c1", "web", "nginx:1.27", "running", "Up 2 hours")));
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_LIST_REQUEST,
                                    3,
                                    new DockerListRequest("req-1", DockerResource.CONTAINERS)),
                            true);

                    DockerContainersResult answer =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_CONTAINERS_RESULT), DockerContainersResult.class);

                    assertEquals("req-1", answer.requestId(), "the answer has to name the request it belongs to");
                    assertEquals(1, answer.containers().size());
                    assertEquals("web", answer.containers().get(0).name());
                    assertEquals("nginx:1.27", answer.containers().get(0).image());
                }
            }
        }
    }

    /**
     * The frame ceiling witness: 1,500 containers would overflow the session's 262,144-character frame, and a
     * control plane that cannot read the answer closes the session - taking the machine's commands and transfers
     * with it. The agent keeps the first 500 and says it did.
     */
    @Test
    void aListThatWouldOverflowTheFrameIsTruncatedAndMarked() throws Exception {
        List<DockerContainersResult.Container> many = IntStream.range(0, 1_500)
                .mapToObj(index -> new DockerContainersResult.Container(
                        "c" + index, "web-" + index, "nginx:1.27", "running", "Up 2 hours"))
                .toList();
        DockerDaemon engine = new Engine(many);
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-many",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_LIST_REQUEST,
                                    3,
                                    new DockerListRequest("req-many", DockerResource.CONTAINERS)),
                            true);

                    DockerContainersResult answer =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_CONTAINERS_RESULT), DockerContainersResult.class);

                    assertEquals(500, answer.containers().size(), "the count cap is the first ceiling");
                    assertTrue(answer.truncated(), "the client has to be able to say the list is partial");
                }
            }
        }
    }

    /**
     * A pull the control plane stopped waiting for is told to stop here too. The engine is not actually involved:
     * the stub polls the same flag the production callback polls, which is the contract that matters.
     */
    @Test
    void aCancelFrameStopsAPullAndTheAnswerIsAFailureNotAResult() throws Exception {
        AtomicBoolean stopped = new AtomicBoolean();
        CountDownLatch pullStarted = new CountDownLatch(1);
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void pullImage(
                    String image,
                    String registryHost,
                    DockerRegistryCredentials credentials,
                    Consumer<Progress> progress,
                    BooleanSupplier cancelled) {
                // The stub behaves like a long-running engine call: it parks on the same cancellation flag the
                // production callback polls, and this test's cancel frame is what has to wake it.
                pullStarted.countDown();
                try {
                    await().atMost(Duration.ofSeconds(5))
                            .pollInterval(Duration.ofMillis(10))
                            .until(cancelled::getAsBoolean);
                } catch (ConditionTimeoutException ignored) {
                    // the pull outlived this prototype's five-second budget; the assertions report the outcome
                }
                stopped.set(cancelled.getAsBoolean());
                throw new DockerUnavailableException("the pull was cancelled", null);
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-cancel",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_PULL_REQUEST,
                                    3,
                                    new DockerPullRequest(
                                            "req-cancel",
                                            "registry.example.com/team/app:1",
                                            new DockerPullAuth("ops", "hunter2"),
                                            "registry.example.com")),
                            true);
                    assertTrue(pullStarted.await(5, TimeUnit.SECONDS), "the pull never reached the engine");
                    conn.sendText(frame(MsgType.DOCKER_PULL_CANCEL, 4, new DockerPullCancel("req-cancel")), true);

                    DockerFailure failure = CODEC.body(readUntil(conn, MsgType.DOCKER_FAILED), DockerFailure.class);

                    assertEquals("req-cancel", failure.requestId());
                    assertTrue(stopped.get(), "the cancel reached the engine callback's flag");
                }
            }
        }
    }

    /**
     * The failure frame's reason is the operator's next step. "the docker engine did not answer" was the same
     * sentence for a bad credential, a missing image and a dead socket; the wrapped class is the fact that tells
     * them apart, and it survives the daemon's own generic wrapper.
     */
    @Test
    void anEngineRefusalKeepsItsOwnReasonRatherThanTheGenericSentence() throws Exception {
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public List<DockerContainersResult.Container> containers() {
                throw new DockerUnavailableException(
                        "the local docker engine did not answer", new NotFoundException("no such container"));
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-reason",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_LIST_REQUEST,
                                    3,
                                    new DockerListRequest("req-reason", DockerResource.CONTAINERS)),
                            true);

                    DockerFailure failure = CODEC.body(readUntil(conn, MsgType.DOCKER_FAILED), DockerFailure.class);

                    assertEquals("req-reason", failure.requestId());
                    assertEquals("NOT_FOUND", failure.reason(), "the wrapped class is the reason the operator needs");
                }
            }
        }
    }

    @Test
    void anEngineThatFailsIsAFailureFrameNotAProtocolViolation() throws Exception {
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public DockerDaemon.Version version() {
                return new DockerDaemon.Version("1.45", "27.0.3", "linux", "aarch64");
            }

            @Override
            public List<DockerContainersResult.Container> containers() {
                throw new IllegalStateException("socket went away");
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-fail",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_LIST_REQUEST,
                                    3,
                                    new DockerListRequest("req-2", DockerResource.CONTAINERS)),
                            true);

                    DockerFailure failure = CODEC.body(readUntil(conn, MsgType.DOCKER_FAILED), DockerFailure.class);

                    assertEquals("req-2", failure.requestId());
                    assertEquals(
                            "ENGINE_UNAVAILABLE",
                            failure.reason(),
                            "the reason is a vocabulary code, never the engine's message: the cause may name"
                                    + " DOCKER_HOST and its text becomes an operator-facing body");
                }
            }
        }
    }

    @Test
    void anActionIsAnsweredWithItsOwnRequestIdAndWhatItDid() throws Exception {
        Engine engine = new Engine(List.of());
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-act",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_ACTION_REQUEST,
                                    3,
                                    new DockerActionRequest("req-act", DockerContainerAction.PAUSE, "web-1", false)),
                            true);

                    DockerActionResult answer =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_ACTION_RESULT), DockerActionResult.class);

                    assertEquals("req-act", answer.requestId());
                    assertEquals(DockerContainerAction.PAUSE, answer.action());
                    assertEquals("web-1", answer.containerId());
                    assertEquals(List.of("PAUSE:web-1:false"), engine.acted, "the engine got exactly what was asked");
                }
            }
        }
    }

    /**
     * A pull is the one Docker request with more than one answer: each tick is its own frame, then the result.
     * The credential has to reach the engine and nowhere else - the frame carries it, the log line does not.
     */
    @Test
    void aPullStreamsItsProgressThenItsResultAndCarriesTheRegistryCredential() throws Exception {
        AtomicReference<String> user = new AtomicReference<>();
        AtomicReference<String> registry = new AtomicReference<>();
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void pullImage(
                    String image,
                    String registryHost,
                    DockerRegistryCredentials credentials,
                    Consumer<Progress> progress,
                    BooleanSupplier cancelled) {
                user.set(credentials == null ? null : credentials.username());
                registry.set(registryHost);
                progress.accept(new DockerDaemon.Progress("Pulling from library/nginx", 1, 10));
                progress.accept(new DockerDaemon.Progress("Downloading", 5, 10));
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-pull",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_PULL_REQUEST,
                                    3,
                                    new DockerPullRequest(
                                            "req-pull",
                                            "registry.example.com/team/app:1",
                                            new DockerPullAuth("ops", "hunter2"),
                                            "registry.example.com")),
                            true);

                    DockerPullProgress first =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_PULL_PROGRESS), DockerPullProgress.class);
                    DockerPullProgress second =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_PULL_PROGRESS), DockerPullProgress.class);
                    DockerPullResult done =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_PULL_RESULT), DockerPullResult.class);

                    assertEquals("req-pull", first.requestId());
                    assertEquals("Pulling from library/nginx", first.status());
                    assertEquals(5, second.current());
                    assertEquals("registry.example.com/team/app:1", done.image());
                    assertEquals("ops", user.get(), "the credential reached the engine as the frame carried it");
                    assertEquals(
                            "registry.example.com",
                            registry.get(),
                            "the address reached the engine, so the header is tied to the image's registry");
                }
            }
        }
    }

    @Test
    void anImageRemovalIsAnsweredWithItsOwnFrame() throws Exception {
        AtomicReference<String> removed = new AtomicReference<>();
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void removeImage(String image, boolean force) {
                removed.set(image + ":" + force);
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-remove",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_IMAGE_REMOVE_REQUEST,
                                    3,
                                    new DockerImageRemoveRequest("req-rm", "nginx:1.27", true)),
                            true);

                    DockerImageRemoveResult done = CODEC.body(
                            readUntil(conn, MsgType.DOCKER_IMAGE_REMOVE_RESULT), DockerImageRemoveResult.class);

                    assertEquals("req-rm", done.requestId());
                    assertEquals("nginx:1.27", done.image());
                    assertEquals("nginx:1.27:true", removed.get());
                }
            }
        }
    }

    /**
     * The ordinary stream: two engine frames, then the engine ends. The answer has to be two chunks with a
     * sequence that starts at one and one close that says the engine completed, all carrying the request id.
     */
    @Test
    void aLogStreamOpensChunksAndClosesWhenTheEngineEnds() throws Exception {
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void logs(
                    String containerId,
                    int tail,
                    boolean follow,
                    Consumer<DockerDaemon.LogChunk> chunks,
                    BooleanSupplier cancelled) {
                chunks.accept(new DockerDaemon.LogChunk("first\n"));
                chunks.accept(new DockerDaemon.LogChunk("second\n"));
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-log",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(MsgType.DOCKER_LOG_OPEN, 3, new DockerLogOpen("req-log", "web-1", 20, false)), true);

                    DockerLogChunk first = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CHUNK), DockerLogChunk.class);
                    DockerLogChunk second = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CHUNK), DockerLogChunk.class);
                    DockerLogClose close = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CLOSE), DockerLogClose.class);

                    assertEquals("req-log", first.requestId());
                    assertEquals(1, first.sequence(), "the first chunk is one, not zero");
                    assertEquals("first\n", first.text());
                    assertEquals(2, second.sequence(), "each chunk of one stream advances by exactly one");
                    assertEquals("second\n", second.text());
                    assertEquals("req-log", close.requestId());
                    assertEquals(DockerLogCloseReason.COMPLETED, close.reason());
                }
            }
        }
    }

    /**
     * A chunk over the protocol's ceiling would fail to construct on the agent and, if it travelled, would be
     * refused by the control plane. The worker splits it and keeps numbering the pieces as one stream.
     */
    @Test
    void aChunkLongerThanTheProtocolCeilingIsSplitAndStillSequenced() throws Exception {
        String longLine = "x".repeat(DockerLogChunk.MAX_TEXT_CHARS + 1);
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void logs(
                    String containerId,
                    int tail,
                    boolean follow,
                    Consumer<DockerDaemon.LogChunk> chunks,
                    BooleanSupplier cancelled) {
                chunks.accept(new DockerDaemon.LogChunk(longLine));
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-log-split",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(MsgType.DOCKER_LOG_OPEN, 3, new DockerLogOpen("req-split", "web-1", 1, false)), true);

                    DockerLogChunk first = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CHUNK), DockerLogChunk.class);
                    DockerLogChunk second = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CHUNK), DockerLogChunk.class);
                    DockerLogClose close = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CLOSE), DockerLogClose.class);

                    assertEquals(DockerLogChunk.MAX_TEXT_CHARS, first.text().length());
                    assertEquals(1, first.sequence());
                    assertEquals(1, second.text().length());
                    assertEquals(2, second.sequence());
                    assertEquals(DockerLogCloseReason.COMPLETED, close.reason());
                }
            }
        }
    }

    /** The control plane's stop is answered with CANCELLED, and the engine saw the flag before it returned. */
    @Test
    void aCancelFrameEndsTheLogStreamWithCancelled() throws Exception {
        CountDownLatch streaming = new CountDownLatch(1);
        AtomicBoolean stopped = new AtomicBoolean();
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void logs(
                    String containerId,
                    int tail,
                    boolean follow,
                    Consumer<DockerDaemon.LogChunk> chunks,
                    BooleanSupplier cancelled) {
                chunks.accept(new DockerDaemon.LogChunk("tick\n"));
                streaming.countDown();
                try {
                    await().atMost(Duration.ofSeconds(5))
                            .pollInterval(Duration.ofMillis(10))
                            .until(cancelled::getAsBoolean);
                    stopped.set(true);
                } catch (ConditionTimeoutException ignored) {
                    // the prototype's own deadline; the assertions below report the outcome
                }
                throw new DockerUnavailableException("the engine stream was closed", null);
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-log-cancel",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(MsgType.DOCKER_LOG_OPEN, 3, new DockerLogOpen("req-stop", "web-1", 5, true)), true);
                    readUntil(conn, MsgType.DOCKER_LOG_CHUNK);
                    assertTrue(streaming.await(5, TimeUnit.SECONDS), "the stream never reached the engine");

                    conn.sendText(frame(MsgType.DOCKER_LOG_CANCEL, 4, new DockerLogCancel("req-stop")), true);

                    DockerLogClose close = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CLOSE), DockerLogClose.class);
                    assertEquals("req-stop", close.requestId());
                    assertEquals(DockerLogCloseReason.CANCELLED, close.reason());
                    assertTrue(stopped.get(), "the cancel reached the flag the engine call polls");
                }
            }
        }
    }

    /**
     * One stream per agent. The second open has to be refused, not queued: a queued drawer would start
     * only after the first closes, which is not what its operator asked for. BUSY is its own reason because the
     * next step is "close the stream you have", not "the engine is unavailable".
     */
    @Test
    void aSecondLogStreamIsRejectedBusyWhileTheFirstIsRunning() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void logs(
                    String containerId,
                    int tail,
                    boolean follow,
                    Consumer<DockerDaemon.LogChunk> chunks,
                    BooleanSupplier cancelled) {
                firstStarted.countDown();
                try {
                    await().atMost(Duration.ofSeconds(5))
                            .pollInterval(Duration.ofMillis(10))
                            .until(cancelled::getAsBoolean);
                } catch (ConditionTimeoutException ignored) {
                    // the prototype's own deadline; the refusal assertion above is the real claim
                }
                throw new DockerUnavailableException("the test released the stream", null);
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-log-busy",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(MsgType.DOCKER_LOG_OPEN, 3, new DockerLogOpen("req-first", "web-1", 5, true)), true);
                    assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "the first stream never reached the engine");

                    conn.sendText(
                            frame(MsgType.DOCKER_LOG_OPEN, 4, new DockerLogOpen("req-second", "web-2", 5, true)), true);

                    DockerFailure busy = CODEC.body(readUntil(conn, MsgType.DOCKER_FAILED), DockerFailure.class);
                    assertEquals("req-second", busy.requestId(), "the refusal names the open that was refused");
                    assertEquals("BUSY", busy.reason());

                    conn.sendText(frame(MsgType.DOCKER_LOG_CANCEL, 5, new DockerLogCancel("req-first")), true);
                    DockerLogClose close = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CLOSE), DockerLogClose.class);
                    assertEquals("req-first", close.requestId());
                    assertEquals(DockerLogCloseReason.CANCELLED, close.reason());
                }
            }
        }
    }

    /**
     * A session that ends must not leave an engine stream reading into a dead socket. The close cancels the
     * stream before the command executor is stopped, so the engine's own flag is the witness that the reader
     * stopped rather than the socket merely going away.
     */
    @Test
    void closingTheSessionCancelsTheStreamBeforeTheSocketDies() throws Exception {
        CountDownLatch streaming = new CountDownLatch(1);
        CountDownLatch cancelledSeen = new CountDownLatch(1);
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void logs(
                    String containerId,
                    int tail,
                    boolean follow,
                    Consumer<DockerDaemon.LogChunk> chunks,
                    BooleanSupplier cancelled) {
                streaming.countDown();
                try {
                    while (!cancelled.getAsBoolean()) {
                        Thread.sleep(10);
                    }
                } catch (InterruptedException e) {
                    // close() sets the flag before it interrupts; the check below is the witness either way.
                    Thread.currentThread().interrupt();
                }
                if (cancelled.getAsBoolean()) {
                    cancelledSeen.countDown();
                }
                throw new DockerUnavailableException("the session ended", null);
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-log-close",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(MsgType.DOCKER_LOG_OPEN, 3, new DockerLogOpen("req-close", "web-1", 5, true)), true);
                    assertTrue(streaming.await(5, TimeUnit.SECONDS), "the stream never reached the engine");

                    client.close();

                    assertTrue(
                            cancelledSeen.await(5, TimeUnit.SECONDS),
                            "the session close set the flag the engine stream polls before the socket died");
                }
            }
        }
    }

    /**
     * A socket that dies is a session that ended, even when the daemon is about to reconnect: the log stream must
     * stop at the death, not keep reading until the replacement session happens to open. The engine's cancel flag
     * is the witness, and it is set before the reconnect path runs.
     */
    @Test
    void aSocketThatDiesCancelsTheStreamItOwned() throws Exception {
        CountDownLatch streaming = new CountDownLatch(1);
        CountDownLatch cancelledSeen = new CountDownLatch(1);
        DockerDaemon engine = new Engine(List.of()) {
            @Override
            public void logs(
                    String containerId,
                    int tail,
                    boolean follow,
                    Consumer<DockerDaemon.LogChunk> chunks,
                    BooleanSupplier cancelled) {
                streaming.countDown();
                try {
                    await().atMost(Duration.ofSeconds(5))
                            .pollInterval(Duration.ofMillis(10))
                            .until(cancelled::getAsBoolean);
                } catch (ConditionTimeoutException ignored) {
                    // the prototype's own deadline; the latch below reports the outcome
                }
                if (cancelled.getAsBoolean()) {
                    cancelledSeen.countDown();
                }
                throw new DockerUnavailableException("the socket died", null);
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-docker-log-die",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(MsgType.DOCKER_LOG_OPEN, 3, new DockerLogOpen("req-die", "web-1", 5, true)), true);
                    assertTrue(streaming.await(5, TimeUnit.SECONDS), "the stream never reached the engine");

                    conn.close();

                    assertTrue(
                            cancelledSeen.await(5, TimeUnit.SECONDS),
                            "the socket's death cancelled the log stream before a replacement could reuse the slot");
                }
            }
        }
    }

    private static void open(LoopbackWebSocket.Connection conn, Future<HelloAck> opening) throws Exception {
        conn.sendText(frame(MsgType.HELLO_ACK, 1, new HelloAck(ProtocolVersion.CURRENT, "s-1", "cred-1", 1_000)), true);
        assertEquals("s-1", opening.get(5, TimeUnit.SECONDS).sessionId());
        Challenge challenge = new Challenge(
                "s-1", OpaqueBytes.of("docker".getBytes(UTF_8)), Instant.now().getEpochSecond() + 60);
        conn.sendText(frame(MsgType.CHALLENGE, 2, challenge), true);
        readAnswer(conn);
    }

    private static void readAnswer(LoopbackWebSocket.Connection conn) throws Exception {
        readUntil(conn, MsgType.CHALLENGE_ANSWER);
    }

    /** Reads until a frame of the wanted type arrives, failing by name rather than hanging. */
    private static DecodedFrame readUntil(LoopbackWebSocket.Connection conn, MsgType wanted) throws Exception {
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
            if (decoded.type() == wanted) {
                return decoded;
            }
        }
        throw new AssertionError("no " + wanted + " arrived within 5s");
    }

    private static String frame(MsgType type, long seq, Object body) {
        return CODEC.encode(ProtocolVersion.CURRENT, type, seq, Instant.now(), body);
    }

    /** An engine whose four lists are fixtures; anything not stubbed fails the way a missing engine does. */
    private static class Engine implements DockerDaemon {

        private final List<DockerContainersResult.Container> containers;
        private final List<String> acted = new ArrayList<>();

        Engine(List<DockerContainersResult.Container> containers) {
            this.containers = containers;
        }

        @Override
        public DockerDaemon.Version version() {
            return new DockerDaemon.Version("1.45", "27.0.3", "linux", "aarch64");
        }

        @Override
        public List<DockerContainersResult.Container> containers() {
            return containers;
        }

        @Override
        public List<DockerImagesResult.Image> images() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<DockerNetworksResult.Network> networks() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public List<DockerVolumesResult.Volume> volumes() {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void perform(DockerContainerAction action, String containerId, boolean force) {
            acted.add(action + ":" + containerId + ":" + force);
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
    }
}
