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
package com.lightningpom.runner;

import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A control plane that says the session protocol and nothing else, so the runner's process entry can be
 * driven end to end without a real deployment.
 *
 * <p>The honest measurement here is the daemon's own loop: it has to resolve its identity, open a session,
 * answer heartbeats, hand a BUILD_OPEN to the build daemon, and come back after the session ends. What this
 * harness deliberately does <em>not</em> do is verify the signed challenge or serve the HTTP enrollment door -
 * both are covered where they live ({@code AgentEnrollmentTest} and the contract suite), and replaying them
 * here would test the fake rather than the runner. The runner is pointed at an identity that is already
 * marked enrolled, so {@code ensureRunnerEnrolled} returns READY without dialling HTTP; the WebSocket is the
 * one surface this class owns.
 */
final class FakeControlPlane implements AutoCloseable {

    private final ServerSocket server;
    private final FrameCodec codec = new FrameCodec();
    private final List<Connection> connections = new CopyOnWriteArrayList<>();
    private final BlockingQueue<Hello> hellos = new LinkedBlockingQueue<>();
    private final BlockingQueue<BuildEnd> buildEnds = new LinkedBlockingQueue<>();
    private final AtomicInteger heartbeats = new AtomicInteger();
    private final AtomicLong sequence = new AtomicLong();
    private final long heartbeatIntervalMillis;
    private volatile boolean closed;

    private FakeControlPlane(ServerSocket server, long heartbeatIntervalMillis) {
        this.server = server;
        this.heartbeatIntervalMillis = heartbeatIntervalMillis;
    }

    static FakeControlPlane start(long heartbeatIntervalMillis) throws IOException {
        ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        FakeControlPlane fake = new FakeControlPlane(server, heartbeatIntervalMillis);
        Thread acceptor =
                Thread.ofPlatform().name("fake-control-plane-accept").daemon().start(fake::acceptLoop);
        return fake;
    }

    URI sessionEndpoint() {
        return URI.create("ws://127.0.0.1:" + server.getLocalPort() + "/api/v1/agent/session");
    }

    /** Blocks until a runner has said HELLO; every call takes the next session's greeting. */
    Hello awaitHello(Duration timeout) {
        try {
            Hello hello = hellos.poll(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            if (hello == null) {
                throw new IllegalStateException("no HELLO within " + timeout);
            }
            return hello;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted waiting for HELLO", e);
        }
    }

    int sessionsAccepted() {
        return connections.size();
    }

    int heartbeats() {
        return heartbeats.get();
    }

    void awaitHeartbeats(int count, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (heartbeats.get() < count && System.nanoTime() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        org.junit.jupiter.api.Assertions.assertTrue(
                heartbeats.get() >= count, "only " + heartbeats.get() + " heartbeats in " + timeout);
    }

    /** Sends one BUILD_OPEN on the most recent session. */
    void openBuild(com.lightningpom.protocol.BuildOpen open) {
        current().send(MsgType.BUILD_OPEN, open);
    }

    BuildEnd awaitBuildEnd(Duration timeout) {
        try {
            BuildEnd end = buildEnds.poll(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            if (end == null) {
                throw new IllegalStateException("no BUILD_END within " + timeout);
            }
            return end;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted waiting for BUILD_END", e);
        }
    }

    /** Drops the current session, which is what makes the daemon prove it comes back. */
    void dropSession() {
        Connection connection = current();
        if (connection != null) {
            connection.close();
        }
    }

    private Connection current() {
        if (connections.isEmpty()) {
            return null;
        }
        return connections.get(connections.size() - 1);
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket socket = server.accept();
                if (closed) {
                    socket.close();
                    return;
                }
                Connection connection = new Connection(socket);
                connections.add(connection);
                Thread.ofPlatform().name("fake-control-plane-read-", 0).daemon().start(() -> readLoop(connection));
            } catch (IOException _) {
                return;
            }
        }
    }

    private void readLoop(Connection connection) {
        while (!closed && !connection.socket.isClosed()) {
            String text;
            try {
                text = connection.receiveText(5_000);
            } catch (java.net.SocketTimeoutException _) {
                continue;
            } catch (IOException _) {
                return;
            }
            if (text == null) {
                return;
            }
            DecodedFrame frame;
            try {
                frame = codec.decode(text);
            } catch (RuntimeException _) {
                continue;
            }
            switch (frame.type()) {
                case HELLO -> {
                    Hello hello = codec.body(frame, Hello.class);
                    hellos.add(hello);
                    // The signed challenge is not verified here (see class note); the ack is what unblocks
                    // the daemon, and its sequence is the request's own so the client pairs them.
                    connection.send(
                            MsgType.HELLO_ACK,
                            new HelloAck(
                                    ProtocolVersion.CURRENT,
                                    "session-" + connections.size(),
                                    "credential-" + connections.size(),
                                    heartbeatIntervalMillis),
                            frame.seq());
                }
                case HEARTBEAT -> {
                    heartbeats.incrementAndGet();
                    connection.send(
                            MsgType.HEARTBEAT,
                            new Heartbeat(0, ProtocolVersion.CURRENT, List.of(), List.of()),
                            frame.seq());
                }
                case BUILD_LOG_CHUNK -> {
                    // Drained so the runner's writes never block; the chunks themselves are asserted by the
                    // contract suite against a real control plane.
                }
                case BUILD_END -> buildEnds.add(codec.body(frame, BuildEnd.class));
                default -> {}
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        for (Connection connection : connections) {
            connection.close();
        }
        try {
            server.close();
        } catch (IOException _) {
            // The test is ending; a closed listener is all this needs.
        }
    }

    /** One accepted socket, carrying the RFC 6455 framing the JDK client speaks. */
    private final class Connection {

        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;

        Connection(Socket raw) throws IOException {
            this.socket = raw;
            this.in = raw.getInputStream();
            this.out = raw.getOutputStream();
            handshake();
        }

        private void handshake() throws IOException {
            String key = secWebSocketKey(readUntilBlankLine());
            byte[] accept;
            try {
                accept = MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1));
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException("every JDK ships SHA-1", e);
            }
            out.write(("HTTP/1.1 101 Switching Protocols\r\n"
                            + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                            + "Sec-WebSocket-Accept: "
                            + java.util.Base64.getEncoder().encodeToString(accept) + "\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }

        private String readUntilBlankLine() throws IOException {
            socket.setSoTimeout(10_000);
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
                int b = in.read();
                if (b < 0) {
                    throw new IOException("peer closed during the opening handshake");
                }
                head.write(b);
            }
            return head.toString(StandardCharsets.ISO_8859_1);
        }

        private static String secWebSocketKey(String request) {
            for (String line : request.split("\r\n")) {
                int colon = line.indexOf(':');
                if (colon > 0
                        && "sec-websocket-key"
                                .equals(line.substring(0, colon).strip().toLowerCase())) {
                    return line.substring(colon + 1).strip();
                }
            }
            throw new IllegalStateException("the client offered no Sec-WebSocket-Key");
        }

        void send(MsgType type, Object body) {
            send(type, body, sequence.incrementAndGet());
        }

        private void send(MsgType type, Object body, long seq) {
            try {
                out.write(frame(type, body, seq));
                out.flush();
            } catch (IOException _) {
                // The daemon will see the socket die, which is itself one of the paths under test.
            }
        }

        private byte[] frame(MsgType type, Object body, long seq) throws IOException {
            String json = codec.encode(ProtocolVersion.CURRENT, type, seq, Instant.now(), body);
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x81);
            if (bytes.length <= 125) {
                frame.write(bytes.length);
            } else {
                frame.write(126);
                frame.write((bytes.length >> 8) & 0xFF);
                frame.write(bytes.length & 0xFF);
            }
            frame.writeBytes(bytes);
            return frame.toByteArray();
        }

        String receiveText(int timeoutMillis) throws IOException {
            socket.setSoTimeout(timeoutMillis);
            StringBuilder assembled = new StringBuilder();
            while (true) {
                int first = in.read();
                if (first < 0) {
                    return assembled.isEmpty() ? null : assembled.toString();
                }
                int second = in.read();
                if (second < 0) {
                    return assembled.isEmpty() ? null : assembled.toString();
                }
                int opcode = first & 0x0F;
                long length = second & 0x7F;
                if (length == 126) {
                    length = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
                } else if (length == 127) {
                    length = 0;
                    for (int i = 0; i < 8; i++) {
                        length = (length << 8) | (in.read() & 0xFF);
                    }
                }
                byte[] mask = new byte[4];
                if ((second & 0x80) != 0) {
                    readFully(mask);
                }
                byte[] payload = new byte[Math.toIntExact(length)];
                readFully(payload);
                if ((second & 0x80) != 0) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i % 4];
                    }
                }
                if (opcode == 1 || opcode == 0) {
                    assembled.append(new String(payload, StandardCharsets.UTF_8));
                }
                if ((first & 0x80) != 0) {
                    return assembled.toString();
                }
            }
        }

        private void readFully(byte[] target) throws IOException {
            int filled = 0;
            while (filled < target.length) {
                int read = in.read(target, filled, target.length - filled);
                if (read < 0) {
                    throw new IOException("peer closed mid-frame");
                }
                filled += read;
            }
        }

        void close() {
            try {
                socket.close();
            } catch (IOException _) {
                // Already gone; dropping the reference is enough.
            }
        }
    }
}
