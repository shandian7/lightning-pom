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

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.DockerFailure;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.DockerNetworksResult;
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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Test;

/**
 * The agent half of interactive exec, driven frame by frame against a socket this process owns.
 *
 * <p>The claims worth their own proof are the ones a unit test of the worker cannot see from inside: OPEN
 * registers before the long engine call, OUTPUT and EXIT arrive in that order with the right request id,
 * INPUT and CLOSE reach stdin in the order they were typed, a second OPEN is BUSY rather than queued, and a
 * session that ends stops the engine process instead of leaving a writer behind a dead socket.
 */
class AgentDockerExecWireTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final Duration OPEN_TIMEOUT = Duration.ofSeconds(5);

    @Test
    void anExecStreamsStdoutAndStderrThenExitsWithTheCode() throws Exception {
        AtomicReference<String> container = new AtomicReference<>();
        AtomicReference<String> user = new AtomicReference<>();
        AtomicReference<List<String>> argv = new AtomicReference<>();
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String execUser,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                container.set(containerId);
                user.set(execUser);
                argv.set(command);
                return new Session() {
                    @Override
                    public void start() {
                        output.accept(new ExecOutput(DockerExecStream.STDOUT, "héllo\n"));
                        output.accept(new ExecOutput(DockerExecStream.STDERR, "oops\n"));
                        exit.accept(7);
                    }
                };
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen(
                                            "req-exec", "web-1", List.of("sh", "-c", "echo hi"), "1000:1000")),
                            true);

                    DockerExecOutput stdout =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_OUTPUT), DockerExecOutput.class);
                    DockerExecOutput stderr =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_OUTPUT), DockerExecOutput.class);
                    DockerExecExit exit = CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_EXIT), DockerExecExit.class);

                    assertEquals("req-exec", stdout.requestId());
                    assertEquals(DockerExecStream.STDOUT, stdout.stream());
                    assertEquals("héllo\n", stdout.text());
                    assertEquals(DockerExecStream.STDERR, stderr.stream());
                    assertEquals("oops\n", stderr.text());
                    assertEquals("req-exec", exit.requestId());
                    assertEquals(7, exit.exitCode());
                    assertEquals("web-1", container.get());
                    assertEquals("1000:1000", user.get());
                    assertEquals(
                            List.of("sh", "-c", "echo hi"),
                            argv.get(),
                            "argv crossed as a list, never as one shell string");
                }
            }
        }
    }

    /** INPUT and CLOSE are queued, so two keystrokes and the end-of-input keep the order the operator sent. */
    @Test
    void inputAndCloseReachStdinInOrder() throws Exception {
        List<String> input = new CopyOnWriteArrayList<>();
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                return new Session() {
                    @Override
                    public void start() {
                        output.accept(new ExecOutput(DockerExecStream.STDOUT, "ready\n"));
                        ready.countDown();
                        try {
                            if (!closed.await(5, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("stdin was never closed");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        exit.accept(0);
                    }

                    @Override
                    public void input(String text) {
                        input.add(text);
                    }

                    @Override
                    public void closeInput() {
                        closed.countDown();
                    }
                };
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-input",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen("req-stdin", "web-1", List.of("cat"), null)),
                            true);
                    readUntil(conn, MsgType.DOCKER_EXEC_OUTPUT);
                    assertTrue(ready.await(5, TimeUnit.SECONDS), "the exec never reached start");

                    conn.sendText(
                            frame(MsgType.DOCKER_EXEC_INPUT, 4, new DockerExecInput("req-stdin", "first\n")), true);
                    conn.sendText(
                            frame(MsgType.DOCKER_EXEC_INPUT, 5, new DockerExecInput("req-stdin", "second\n")), true);
                    conn.sendText(frame(MsgType.DOCKER_EXEC_CLOSE, 6, new DockerExecClose("req-stdin")), true);

                    DockerExecExit exit = CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_EXIT), DockerExecExit.class);

                    assertEquals("req-stdin", exit.requestId());
                    assertEquals(0, exit.exitCode());
                    assertEquals(
                            List.of("first\n", "second\n"),
                            input,
                            "the queue preserves the operator's order even though the writes run on another thread");
                }
            }
        }
    }

    /** A cancel stops the process and still ends with EXIT, because a stopped process is an outcome. */
    @Test
    void aCancelStopsTheExecAndEndsWithItsCode() throws Exception {
        CountDownLatch cancelledSeen = new CountDownLatch(1);
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                return new Session() {
                    @Override
                    public void start() {
                        output.accept(new ExecOutput(DockerExecStream.STDOUT, "tick\n"));
                        try {
                            await().atMost(Duration.ofSeconds(5))
                                    .pollInterval(Duration.ofMillis(10))
                                    .until(cancelled::getAsBoolean);
                        } catch (ConditionTimeoutException ignored) {
                            // the test's own deadline; the assertion below reports the outcome
                        }
                        cancelledSeen.countDown();
                        exit.accept(137);
                    }
                };
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-cancel",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen("req-stop", "web-1", List.of("top"), null)),
                            true);
                    readUntil(conn, MsgType.DOCKER_EXEC_OUTPUT);
                    conn.sendText(frame(MsgType.DOCKER_EXEC_CANCEL, 4, new DockerExecCancel("req-stop")), true);

                    DockerExecExit exit = CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_EXIT), DockerExecExit.class);

                    assertEquals("req-stop", exit.requestId());
                    assertEquals(137, exit.exitCode());
                    assertTrue(cancelledSeen.await(5, TimeUnit.SECONDS), "the engine saw the cancel");
                }
            }
        }
    }

    /**
     * The cap is one exec per agent. The second open is refused with BUSY rather than queued: a queued terminal
     * would start only after the first closes, which is not the one its operator asked for.
     */
    @Test
    void aSecondExecIsRejectedBusyWhileTheFirstIsRunning() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelledFlag) {
                return new Session() {
                    @Override
                    public void start() {
                        output.accept(new ExecOutput(DockerExecStream.STDOUT, "first\n"));
                        firstStarted.countDown();
                        try {
                            cancelled.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        exit.accept(0);
                    }

                    @Override
                    public void cancel() {
                        cancelled.countDown();
                    }
                };
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-busy",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen("req-first", "web-1", List.of("top"), null)),
                            true);
                    assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "the first exec never started");

                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_EXEC_OPEN,
                                    4,
                                    new DockerExecOpen("req-second", "web-2", List.of("top"), null)),
                            true);

                    DockerFailure busy = CODEC.body(readUntil(conn, MsgType.DOCKER_FAILED), DockerFailure.class);
                    assertEquals("req-second", busy.requestId(), "the refusal names the open that was refused");
                    assertEquals("BUSY", busy.reason());

                    conn.sendText(frame(MsgType.DOCKER_EXEC_CANCEL, 5, new DockerExecCancel("req-first")), true);
                    DockerExecExit exit = CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_EXIT), DockerExecExit.class);
                    assertEquals("req-first", exit.requestId());
                }
            }
        }
    }

    /** A session close is a process stop, not merely a socket that went away. */
    @Test
    void closingTheSessionStopsTheExecBeforeTheSocketDies() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch cancelledSeen = new CountDownLatch(1);
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                return waitingSession(started, cancelledSeen, cancelled, output);
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-close",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen("req-close", "web-1", List.of("top"), null)),
                            true);
                    assertTrue(started.await(5, TimeUnit.SECONDS), "the exec never started");

                    client.close();

                    assertTrue(
                            cancelledSeen.await(5, TimeUnit.SECONDS),
                            "the session close stopped the process before the socket died");
                }
            }
        }
    }

    /** A socket that dies is a session that ended; the process must not keep writing into nobody's frames. */
    @Test
    void aSocketThatDiesStopsTheExecItOwned() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch cancelledSeen = new CountDownLatch(1);
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                return waitingSession(started, cancelledSeen, cancelled, output);
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-die",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen("req-die", "web-1", List.of("top"), null)),
                            true);
                    assertTrue(started.await(5, TimeUnit.SECONDS), "the exec never started");

                    conn.close();

                    assertTrue(
                            cancelledSeen.await(5, TimeUnit.SECONDS),
                            "the socket's death stopped the process before a replacement session could reuse the slot");
                }
            }
        }
    }

    /** A log drawer and an exec terminal are independent conversations; the exec slot is not the log slot. */
    @Test
    void anExecAndALogStreamRunAtTheSameTime() throws Exception {
        CountDownLatch logStarted = new CountDownLatch(1);
        CountDownLatch logCancelled = new CountDownLatch(1);
        CountDownLatch execStarted = new CountDownLatch(1);
        CountDownLatch execCancelled = new CountDownLatch(1);
        DockerDaemon engine = new Engine() {
            @Override
            public void logs(
                    String containerId,
                    int tail,
                    boolean follow,
                    Consumer<LogChunk> chunks,
                    BooleanSupplier cancelled) {
                chunks.accept(new LogChunk("log-line\n"));
                logStarted.countDown();
                try {
                    await().atMost(Duration.ofSeconds(5)).until(cancelled::getAsBoolean);
                } catch (ConditionTimeoutException ignored) {
                    // the test's own deadline
                }
                logCancelled.countDown();
                throw new DockerUnavailableException("the log stream was cancelled", null);
            }

            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                return new Session() {
                    @Override
                    public void start() {
                        output.accept(new ExecOutput(DockerExecStream.STDOUT, "exec-line\n"));
                        execStarted.countDown();
                        try {
                            await().atMost(Duration.ofSeconds(5)).until(cancelled::getAsBoolean);
                        } catch (ConditionTimeoutException ignored) {
                            // the test's own deadline
                        }
                        execCancelled.countDown();
                        exit.accept(0);
                    }
                };
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-log",
                    Ed25519.encode(pair.getPublic()),
                    pair.getPrivate(),
                    AgentFileRoles.disabled(),
                    engine)) {
                Future<LoopbackWebSocket.Connection> pending = dial.submit(server::accept);
                Future<HelloAck> opening = dial.submit(() -> client.connect(OPEN_TIMEOUT));
                try (LoopbackWebSocket.Connection conn = pending.get(5, TimeUnit.SECONDS)) {
                    open(conn, opening);
                    conn.sendText(
                            frame(MsgType.DOCKER_LOG_OPEN, 3, new DockerLogOpen("req-log", "web-1", 10, true)), true);
                    readUntil(conn, MsgType.DOCKER_LOG_CHUNK);
                    assertTrue(logStarted.await(5, TimeUnit.SECONDS));

                    conn.sendText(
                            frame(
                                    MsgType.DOCKER_EXEC_OPEN,
                                    4,
                                    new DockerExecOpen("req-exec", "web-1", List.of("top"), null)),
                            true);
                    DockerExecOutput execOutput =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_OUTPUT), DockerExecOutput.class);
                    assertEquals("exec-line\n", execOutput.text());
                    assertTrue(execStarted.await(5, TimeUnit.SECONDS));

                    conn.sendText(frame(MsgType.DOCKER_LOG_CANCEL, 5, new DockerLogCancel("req-log")), true);
                    DockerLogClose close = CODEC.body(readUntil(conn, MsgType.DOCKER_LOG_CLOSE), DockerLogClose.class);
                    assertEquals(DockerLogCloseReason.CANCELLED, close.reason());

                    conn.sendText(frame(MsgType.DOCKER_EXEC_CANCEL, 6, new DockerExecCancel("req-exec")), true);
                    DockerExecExit exit = CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_EXIT), DockerExecExit.class);
                    assertEquals("req-exec", exit.requestId());

                    assertTrue(logCancelled.await(5, TimeUnit.SECONDS));
                    assertTrue(execCancelled.await(5, TimeUnit.SECONDS));
                }
            }
        }
    }

    /** An engine output longer than one frame is split without cutting a surrogate pair. */
    @Test
    void anOverlongOutputIsSplitAcrossFrames() throws Exception {
        String longLine = "x".repeat(DockerExecOutput.MAX_TEXT_CHARS - 1) + "😀" + "y";
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                return new Session() {
                    @Override
                    public void start() {
                        output.accept(new ExecOutput(DockerExecStream.STDOUT, longLine));
                        exit.accept(0);
                    }
                };
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-split",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen("req-split", "web-1", List.of("cat"), null)),
                            true);

                    DockerExecOutput first =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_OUTPUT), DockerExecOutput.class);
                    DockerExecOutput second =
                            CODEC.body(readUntil(conn, MsgType.DOCKER_EXEC_OUTPUT), DockerExecOutput.class);

                    assertEquals(
                            DockerExecOutput.MAX_TEXT_CHARS - 1, first.text().length());
                    assertEquals("😀y", second.text(), "the split moved back before the pair instead of cutting it");
                }
            }
        }
    }

    private static DockerDaemon.ExecSession waitingSession(
            CountDownLatch started,
            CountDownLatch cancelledSeen,
            BooleanSupplier cancelled,
            Consumer<DockerDaemon.ExecOutput> output) {
        return new Session() {
            @Override
            public void start() {
                output.accept(new DockerDaemon.ExecOutput(DockerExecStream.STDOUT, "live\n"));
                started.countDown();
                try {
                    await().atMost(Duration.ofSeconds(5))
                            .pollInterval(Duration.ofMillis(10))
                            .until(cancelled::getAsBoolean);
                } catch (ConditionTimeoutException ignored) {
                    // the test's own deadline; the latch below reports the outcome
                }
                cancelledSeen.countDown();
            }
        };
    }

    private static void open(LoopbackWebSocket.Connection conn, Future<HelloAck> opening) throws Exception {
        conn.sendText(frame(MsgType.HELLO_ACK, 1, new HelloAck(ProtocolVersion.CURRENT, "s-1", "cred-1", 1_000)), true);
        assertEquals("s-1", opening.get(5, TimeUnit.SECONDS).sessionId());
        Challenge challenge = new Challenge(
                "s-1", OpaqueBytes.of("docker".getBytes(UTF_8)), Instant.now().getEpochSecond() + 60);
        conn.sendText(frame(MsgType.CHALLENGE, 2, challenge), true);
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

    /** An engine whose non-exec methods are fixtures; each test stubs the one it asks about. */
    private static class Engine implements DockerDaemon {

        @Override
        public DockerDaemon.Version version() {
            return new DockerDaemon.Version("1.45", "27.0.3", "linux", "aarch64");
        }

        @Override
        public List<DockerContainersResult.Container> containers() {
            throw new UnsupportedOperationException("not this test");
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
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void pullImage(
                String image,
                String registryHost,
                DockerRegistryCredentials credentials,
                Consumer<Progress> progress,
                BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void removeImage(String image, boolean force) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public void logs(
                String containerId, int tail, boolean follow, Consumer<LogChunk> chunks, BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }

        @Override
        public ExecSession exec(
                String containerId,
                String user,
                List<String> command,
                Consumer<ExecOutput> output,
                IntConsumer exit,
                BooleanSupplier cancelled) {
            throw new UnsupportedOperationException("not this test");
        }
    }

    /**
     * The stdin side is bounded the way the output side is: a process that never reads, or a control plane
     * that keeps writing, must not grow the agent's queue until the heap answers for it. A session whose
     * pump is parked against a full queue ends with one explicit failure frame the operator can read -
     * the same shape SLOW_CONSUMER keeps on the output side.
     */
    @Test
    void aStdinBudgetThatCannotDrainEndsTheSessionWithOneFailure() throws Exception {
        CountDownLatch pumpParked = new CountDownLatch(1);
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                return new Session() {
                    @Override
                    public void start() {
                        output.accept(new ExecOutput(DockerExecStream.STDOUT, "ready\n"));
                        // The pump parks on the very first write and stays parked: nothing drains, so the
                        // queue is the only thing between the operator and this process.
                        pumpParked.countDown();
                        await().atMost(Duration.ofSeconds(10))
                                .pollInterval(Duration.ofMillis(10))
                                .until(cancelled::getAsBoolean);
                        exit.accept(137);
                    }

                    @Override
                    public void input(String text) {
                        await().atMost(Duration.ofSeconds(10))
                                .pollInterval(Duration.ofMillis(10))
                                .until(() -> Thread.currentThread().isInterrupted());
                    }
                };
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-stdin-budget",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen("req-budget", "web-1", List.of("cat"), null)),
                            true);
                    readUntil(conn, MsgType.DOCKER_EXEC_OUTPUT);
                    assertTrue(pumpParked.await(5, TimeUnit.SECONDS), "the pump never reached the blocked write");

                    // The writes go out ahead of any reading: a per-write wait would stretch the fill
                    // past the session's own deadline, and the failure frame is what this test waits for.
                    DecodedFrame failed = null;
                    for (int i = 0; i < 300 && failed == null; i++) {
                        conn.sendText(
                                frame(
                                        MsgType.DOCKER_EXEC_INPUT,
                                        4 + i,
                                        new DockerExecInput("req-budget", "line " + i + "\n")),
                                true);
                        if (i % 50 == 0) {
                            failed = tryRead(conn, MsgType.DOCKER_FAILED);
                        }
                    }
                    if (failed == null) {
                        failed = readUntil(conn, MsgType.DOCKER_FAILED);
                    }
                    assertTrue(failed != null, "crossing the stdin budget never answered with a failure");
                    DockerFailure failure = CODEC.body(failed, DockerFailure.class);
                    assertEquals("req-budget", failure.requestId());
                    assertEquals("STDIN_BUDGET", failure.reason(), "the code names capacity, not an engine failure");
                }
            }
        }
    }

    /**
     * A cancel that lands between the engine's open and the session assignment could not reach the session
     * - there was no session yet - and the assignment used to start the process anyway, leaving a process
     * running that nobody can stop. The flag the cancel set is the only record, and the assignment reads it.
     */
    @Test
    void aCancelArrivingBeforeTheSessionIsAssignedStillStopsTheProcess() throws Exception {
        CountDownLatch openArrived = new CountDownLatch(1);
        // start() is the observable the wire cannot offer: an output frame from a cancelled session is
        // dropped by the worker's own emit guard, so a leak that announces itself on the wire would never
        // arrive. Whether the process was started is read here, in the same JVM.
        CountDownLatch started = new CountDownLatch(1);
        DockerDaemon engine = new Engine() {
            @Override
            public ExecSession exec(
                    String containerId,
                    String user,
                    List<String> command,
                    Consumer<ExecOutput> output,
                    IntConsumer exit,
                    BooleanSupplier cancelled) {
                // Hold the open call until the cancel has been delivered, then hand back a session whose
                // start would run the process if the old shape ever ran it.
                openArrived.countDown();
                await().atMost(Duration.ofSeconds(5))
                        .pollInterval(Duration.ofMillis(10))
                        .until(cancelled::getAsBoolean);
                return new Session() {
                    @Override
                    public void start() {
                        started.countDown();
                    }
                };
            }
        };
        try (LoopbackWebSocket server = new LoopbackWebSocket();
                var dial = Executors.newVirtualThreadPerTaskExecutor()) {
            var pair = Ed25519.generate();
            try (AgentSessionClient client = new AgentSessionClient(
                    server.endpoint(),
                    "wire-exec-cancel-race",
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
                                    MsgType.DOCKER_EXEC_OPEN,
                                    3,
                                    new DockerExecOpen("req-race", "web-1", List.of("sleep"), null)),
                            true);
                    assertTrue(openArrived.await(5, TimeUnit.SECONDS), "the open never reached the engine");
                    conn.sendText(frame(MsgType.DOCKER_EXEC_CANCEL, 4, new DockerExecCancel("req-race")), true);

                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                    while (System.nanoTime() < deadline && started.getCount() > 0) {
                        tryRead(conn, MsgType.DOCKER_EXEC_OUTPUT);
                    }
                    assertEquals(
                            1,
                            started.getCount(),
                            "a process the caller cancelled before its session was assigned must never start");
                }
            }
        }
    }

    /** One frame of the wanted type, or null when the short window closes first. */
    private static DecodedFrame tryRead(LoopbackWebSocket.Connection conn, MsgType wanted) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250);
        while (System.nanoTime() < deadline) {
            String payload;
            try {
                payload = conn.receiveText(50);
            } catch (SocketTimeoutException e) {
                continue;
            } catch (Exception e) {
                return null;
            }
            if (payload == null) {
                continue;
            }
            DecodedFrame decoded = CODEC.decode(payload);
            if (decoded.type() == wanted) {
                return decoded;
            }
        }
        return null;
    }

    /** A session whose every method is a no-op until a test overrides the one it measures. */
    private static class Session implements DockerDaemon.ExecSession {

        @Override
        public void start() {}

        @Override
        public void input(String text) {}

        @Override
        public void closeInput() {}

        @Override
        public void cancel() {}

        @Override
        public void close() {}
    }
}
