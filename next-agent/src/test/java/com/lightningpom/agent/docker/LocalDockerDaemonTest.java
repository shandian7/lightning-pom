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
package com.lightningpom.agent.docker;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.transport.DockerHttpClient;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * The agent-side client against a socket this process owns.
 *
 * <p>No Docker daemon is needed and none is used: the engine API is HTTP, so a JDK {@link HttpServer} can
 * answer {@code /version} with the same bytes a real engine would. That makes the mapping and the failure
 * translation testable on a CI machine that has never installed Docker, which is the only way this claim
 * stays true after the first person without Docker runs the build.
 */
class LocalDockerDaemonTest {

    @Test
    void theEnginesAnswerIsMappedWithoutInventingAnything() throws Exception {
        try (AnsweringEngine engine = AnsweringEngine.answering(
                "{\"ApiVersion\":\"1.45\",\"Version\":\"27.0.3\",\"Os\":\"linux\",\"Arch\":\"aarch64\"}")) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerDaemon.Version version = daemon.version();

                assertEquals("1.45", version.apiVersion(), "the api version is the engine's, not a guess");
                assertEquals("27.0.3", version.engineVersion(), "the engine version is the engine's");
                assertEquals("linux", version.operatingSystem(), "the operating system is the engine's");
                assertEquals("aarch64", version.architecture(), "the architecture is the engine's");
            }
        }
    }

    @Test
    void aFieldAnOlderEngineOmitsBecomesEmptyRatherThanBreakingTheAnswer() throws Exception {
        try (AnsweringEngine engine = AnsweringEngine.answering("{\"ApiVersion\":\"1.41\"}")) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerDaemon.Version version = daemon.version();

                assertEquals("1.41", version.apiVersion(), "the field that was there is still read");
                assertEquals("", version.engineVersion(), "an absent field is empty, not a null that travels on");
                assertEquals("", version.operatingSystem(), "an absent field is empty, not a null that travels on");
                assertEquals("", version.architecture(), "an absent field is empty, not a null that travels on");
            }
        }
    }

    @Test
    void noEngineAtAllIsOneAnswerAndTheMessageDoesNotCarryTheHost() throws Exception {
        int port;
        try (ServerSocket closed = new ServerSocket(0)) {
            port = closed.getLocalPort();
        }
        DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                .withDockerHost("tcp://127.0.0.1:" + port)
                .build();

        try (LocalDockerDaemon daemon = new LocalDockerDaemon(config)) {
            DockerUnavailableException refused = assertThrows(DockerUnavailableException.class, daemon::version);

            assertEquals(
                    "the local docker engine did not answer",
                    refused.getMessage(),
                    "the operator-facing sentence is the same for every way of not answering");
            assertFalse(
                    refused.getMessage().contains("127.0.0.1"),
                    "the message must not echo DOCKER_HOST, which can carry credentials: " + refused.getMessage());
            assertTrue(refused.getCause() != null, "the real reason is kept for a debugger, not for the log");
        }
    }

    @Test
    void theFourListsAreReadFromTheEnginesOwnJson() throws Exception {
        try (AnsweringEngine engine = AnsweringEngine.answering(
                "{\"ApiVersion\":\"1.45\",\"Version\":\"27.0.3\",\"Os\":\"linux\",\"Arch\":\"aarch64\"}",
                Map.of(
                        "/containers/json",
                        "[{\"Id\":\"c1\",\"Names\":[\"/web\"],\"Image\":\"nginx:1.27\","
                                + "\"State\":\"running\",\"Status\":\"Up 2 hours\"}]",
                        "/images/json",
                        "[{\"Id\":\"sha256:i1\",\"RepoTags\":[\"nginx:1.27\"],\"Size\":142000000,"
                                + "\"Created\":1700000000}]",
                        "/networks",
                        "[{\"Id\":\"n1\",\"Name\":\"bridge\",\"Driver\":\"bridge\",\"Scope\":\"local\"}]",
                        "/volumes",
                        "{\"Volumes\":[{\"Name\":\"data\",\"Driver\":\"local\","
                                + "\"Mountpoint\":\"/var/lib/docker/volumes/data/_data\"}]}"))) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerContainersResult.Container container = daemon.containers().get(0);
                assertEquals("c1", container.id());
                assertEquals("web", container.name(), "the engine's leading slash is the API's, not the name");
                assertEquals("nginx:1.27", container.image());
                assertEquals("running", container.state());
                assertEquals("Up 2 hours", container.status());

                DockerImagesResult.Image image = daemon.images().get(0);
                assertEquals("sha256:i1", image.id());
                assertEquals(List.of("nginx:1.27"), image.repoTags());
                assertEquals(142000000L, image.sizeBytes());
                assertEquals(1700000000L, image.createdEpochSeconds());

                DockerNetworksResult.Network network = daemon.networks().get(0);
                assertEquals("bridge", network.name());
                assertEquals("bridge", network.driver());
                assertEquals("local", network.scope());

                DockerVolumesResult.Volume volume = daemon.volumes().get(0);
                assertEquals("data", volume.name());
                assertEquals("local", volume.driver());
                assertEquals("/var/lib/docker/volumes/data/_data", volume.mountpoint());
            }
        }
    }

    @Test
    void anEngineThatFailsWhileListingBecomesTheSameUnavailableAnswer() throws Exception {
        try (AnsweringEngine engine =
                AnsweringEngine.answering("{\"ApiVersion\":\"1.45\"}", Map.of("/containers/json", "not json at all"))) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerUnavailableException refused = assertThrows(DockerUnavailableException.class, daemon::containers);

                assertTrue(
                        refused.getMessage().contains("containers"),
                        "the sentence names the list that failed, so an operator log says which read broke: "
                                + refused.getMessage());
                assertFalse(
                        refused.getMessage().contains("127.0.0.1"),
                        "and still never echoes the host: " + refused.getMessage());
            }
        }
    }

    @Test
    void actionsGoToTheEnginesOwnPathsAndRemoveCarriesForce() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                .withDockerHost("tcp://127.0.0.1:" + server.getAddress().getPort())
                .build();
        try (LocalDockerDaemon daemon = new LocalDockerDaemon(config)) {
            daemon.perform(DockerContainerAction.START, "web-1", false);
            daemon.perform(DockerContainerAction.REMOVE, "web-1", true);
        } finally {
            server.stop(0);
        }

        assertTrue(
                requests.stream().anyMatch(r -> r.equals("POST /containers/web-1/start")),
                "start is the engine's own POST, not a shell string: " + requests);
        assertTrue(
                requests.stream().anyMatch(r -> r.startsWith("DELETE /containers/web-1") && r.contains("force=true")),
                "remove carries the force flag through to the engine: " + requests);
    }

    /**
     * Docker's log response is not one JSON document: it is a multiplexed byte stream, an eight-byte header
     * (stream number, three zeroes, big-endian length) before each payload. This endpoint speaks that format
     * over a real chunked HTTP response, which is the only way the adapter's frame decoding can be measured
     * without an engine on the machine.
     */
    @Test
    void theLogStreamDecodesStdoutAndStderrAsUtf8AndPassesTheQuery() throws Exception {
        try (LogEndpoint endpoint = new LogEndpoint(exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/vnd.docker.raw-stream");
            exchange.sendResponseHeaders(200, 0);
            writeLogFrame(exchange, 1, "héllo\n");
            writeLogFrame(exchange, 1, "");
            writeLogFrame(exchange, 2, "oops\n");
        })) {
            List<DockerDaemon.LogChunk> chunks = new ArrayList<>();
            try (LocalDockerDaemon daemon = endpoint.daemon()) {
                daemon.logs("web-1", 25, false, chunks::add, () -> false);
            }

            assertEquals(2, chunks.size(), "stdout and stderr both arrive");
            assertEquals("héllo\n", chunks.get(0).text(), "the payload is decoded as UTF-8, not as bytes");
            assertEquals("oops\n", chunks.get(1).text());
            String requested = endpoint.requested();
            assertTrue(requested.contains("/containers/web-1/logs"), requested);
            assertTrue(requested.contains("tail=25"), requested);
            assertFalse(
                    requested.contains("follow=true"), "a snapshot must not ask the engine to follow: " + requested);
            assertTrue(requested.contains("stdout=true"), requested);
            assertTrue(requested.contains("stderr=true"), requested);
        }
    }

    /**
     * The reason the port is a stream rather than a list method: a followed log is silent for as long as the
     * container is, so the cancel must close the engine connection from its own watcher instead of waiting for
     * the next line. The failing write on the engine side is the witness that the HTTP response was closed.
     */
    @Test
    void cancellingALogStreamClosesTheEngineConnectionAndReportsTheCancel() throws Exception {
        try (LogEndpoint endpoint = new LogEndpoint(exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/vnd.docker.raw-stream");
            exchange.sendResponseHeaders(200, 0);
            writeLogFrame(exchange, 1, "first\n");
            while (true) {
                Thread.sleep(20);
                writeLogFrame(exchange, 1, "still-open\n");
            }
        })) {
            AtomicBoolean cancelled = new AtomicBoolean();
            CountDownLatch firstChunk = new CountDownLatch(1);
            try (LocalDockerDaemon daemon = endpoint.daemon();
                    var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<?> stream = threads.submit(() -> {
                    DockerUnavailableException failure = assertThrows(
                            DockerUnavailableException.class,
                            () -> daemon.logs("web-1", 5, true, chunk -> firstChunk.countDown(), cancelled::get));
                    String chain = messages(failure);
                    assertTrue(chain.contains("cancelled"), "the cancel is the reason the caller is given: " + chain);
                });

                assertTrue(firstChunk.await(5, TimeUnit.SECONDS), "the engine's first frame never arrived");
                cancelled.set(true);
                stream.get(5, TimeUnit.SECONDS);
                assertTrue(
                        endpoint.awaitClientClose(5, TimeUnit.SECONDS),
                        "the cancel closed the HTTP response under the engine stream");
            }
        }
    }

    /**
     * The caller's sink is what turns a frame into a session send; when it fails there is no channel left for
     * this stream, so the engine read must stop instead of pumping into a consumer that will keep failing.
     */
    @Test
    void aConsumerThatFailsStopsTheEngineStream() throws Exception {
        try (LogEndpoint endpoint = new LogEndpoint(exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/vnd.docker.raw-stream");
            exchange.sendResponseHeaders(200, 0);
            while (true) {
                writeLogFrame(exchange, 1, "line\n");
                Thread.sleep(20);
            }
        })) {
            try (LocalDockerDaemon daemon = endpoint.daemon()) {
                DockerUnavailableException failure = assertThrows(
                        DockerUnavailableException.class,
                        () -> daemon.logs(
                                "web-1",
                                5,
                                true,
                                chunk -> {
                                    throw new IllegalStateException("the frame sink is broken");
                                },
                                () -> false));

                String chain = messages(failure);
                assertTrue(chain.contains("the frame sink is broken"), "the consumer's failure is kept: " + chain);
                assertTrue(
                        endpoint.awaitClientClose(5, TimeUnit.SECONDS),
                        "the failed consumer closed the HTTP response under the engine stream");
            }
        }
    }

    @Test
    void anEngineThatFailsTheLogStreamIsTheSameUnavailableAnswer() throws Exception {
        try (LogEndpoint endpoint = new LogEndpoint(exchange -> exchange.sendResponseHeaders(500, -1))) {
            try (LocalDockerDaemon daemon = endpoint.daemon()) {
                DockerUnavailableException failure = assertThrows(
                        DockerUnavailableException.class,
                        () -> daemon.logs("web-1", 5, false, chunk -> {}, () -> false));

                assertTrue(
                        failure.getMessage().contains("logs"),
                        "the sentence names what failed so an operator log says which call broke: "
                                + failure.getMessage());
                assertFalse(
                        failure.getMessage().contains("127.0.0.1"),
                        "and still never echoes the host: " + failure.getMessage());
                assertTrue(failure.getCause() != null, "the real reason is kept for a debugger, not for the log");
            }
        }
    }

    /**
     * The argv list is what makes exec different from the old shell-string route: the engine receives its own
     * JSON array, and the user is a separate field. Both pipes decode as UTF-8 and a non-zero code survives.
     */
    @Test
    void execSendsArgvAndUserDecodesBothPipesAndReportsTheExitCode() throws Exception {
        try (ExecTransport engine = new ExecTransport(
                (out, stdin) -> {
                    writeFrame(out, 1, "héllo\n");
                    writeFrame(out, 1, "");
                    writeFrame(out, 2, "oops\n");
                },
                "{\"Running\":false,\"ExitCode\":3}")) {
            List<DockerDaemon.ExecOutput> output = new ArrayList<>();
            AtomicReference<Integer> exitCode = new AtomicReference<>();
            try (LocalDockerDaemon daemon = engine.daemon();
                    DockerDaemon.ExecSession session = daemon.exec(
                            "web-1",
                            "1000:1000",
                            List.of("sh", "-c", "echo héllo"),
                            output::add,
                            exitCode::set,
                            () -> false)) {
                session.start();
            }

            String create = engine.createBody();
            assertTrue(create.contains("\"Cmd\":[\"sh\",\"-c\",\"echo héllo\"]"), create);
            assertTrue(create.contains("\"User\":\"1000:1000\""), create);
            assertTrue(create.contains("\"AttachStdin\":true"), create);
            assertTrue(create.contains("\"Tty\":false"), create);
            assertTrue(
                    engine.requests().contains("POST /containers/web-1/exec"),
                    engine.requests().toString());
            assertTrue(
                    engine.requests().contains("POST /exec/exec-1/start"),
                    engine.requests().toString());
            assertTrue(
                    engine.requests().contains("GET /exec/exec-1/json"),
                    engine.requests().toString());

            assertEquals(2, output.size(), "stdout and stderr both arrive, and an empty frame is dropped");
            assertEquals(DockerExecStream.STDOUT, output.get(0).stream());
            assertEquals("héllo\n", output.get(0).text());
            assertEquals(DockerExecStream.STDERR, output.get(1).stream());
            assertEquals("oops\n", output.get(1).text());
            assertEquals(3, exitCode.get(), "a non-zero exit is an answer, not a failed call");
        }
    }

    /** A null or blank user means the container's own user, so the engine must not receive an override. */
    @Test
    void aBlankExecUserIsNotSentToTheEngine() throws Exception {
        try (ExecTransport engine = new ExecTransport((out, stdin) -> {}, "{\"Running\":false,\"ExitCode\":0}")) {
            try (LocalDockerDaemon daemon = engine.daemon();
                    DockerDaemon.ExecSession session =
                            daemon.exec("web-1", " ", List.of("true"), chunk -> {}, code -> {}, () -> false)) {
                session.start();
            }
            assertTrue(
                    engine.createBody().contains("\"User\":null"),
                    "a blank user stays the engine's default rather than becoming an empty override: "
                            + engine.createBody());
        }
    }

    /**
     * The stdin pipe is attached to the engine request, and closing it is EOF. The engine handler reads the
     * body only after the close, which is the witness that the bytes were forwarded rather than buffered.
     */
    @Test
    void execInputReachesTheEngineStdinAndCloseEndsIt() throws Exception {
        AtomicReference<String> stdin = new AtomicReference<>();
        ExecTransport engine = new ExecTransport(
                (out, input) -> {
                    stdin.set(new String(input.readAllBytes(), UTF_8));
                    writeFrame(out, 1, "done\n");
                },
                "{\"Running\":false,\"ExitCode\":0}");
        try (engine;
                LocalDockerDaemon daemon = engine.daemon();
                var threads = Executors.newVirtualThreadPerTaskExecutor();
                DockerDaemon.ExecSession session =
                        daemon.exec("web-1", null, List.of("cat"), chunk -> {}, code -> {}, () -> false)) {
            Future<?> running = threads.submit(session::start);
            assertTrue(engine.awaitStart(5, TimeUnit.SECONDS), "the exec start request never reached the engine");

            session.input("héllo\n");
            session.closeInput();
            running.get(5, TimeUnit.SECONDS);

            assertEquals("héllo\n", stdin.get(), "the engine's stdin received the UTF-8 bytes and then EOF");
        }
    }

    /**
     * There is no exec-kill endpoint in the engine API, so cancel closes the attach stream and reports an
     * unknown code rather than inventing zero. The failed write on the engine side is the witness that the
     * response stream was really closed.
     */
    @Test
    void cancellingAnExecClosesTheEngineStreamAndReportsAnUnknownCode() throws Exception {
        ExecTransport engine = new ExecTransport(
                (out, stdin) -> {
                    writeFrame(out, 1, "first\n");
                    while (true) {
                        Thread.sleep(20);
                        writeFrame(out, 1, "still-open\n");
                    }
                },
                "{\"Running\":false}");
        CountDownLatch firstOutput = new CountDownLatch(1);
        AtomicReference<Integer> exitCode = new AtomicReference<>();
        try (engine;
                LocalDockerDaemon daemon = engine.daemon();
                var threads = Executors.newVirtualThreadPerTaskExecutor();
                DockerDaemon.ExecSession session = daemon.exec(
                        "web-1", null, List.of("top"), chunk -> firstOutput.countDown(), exitCode::set, () -> false)) {
            Future<?> running = threads.submit(session::start);
            assertTrue(firstOutput.await(5, TimeUnit.SECONDS), "the engine's first frame never arrived");
            session.cancel();
            running.get(5, TimeUnit.SECONDS);

            assertEquals(-1, exitCode.get(), "a cancelled exec whose code is gone reports UNKNOWN_EXIT_CODE, not zero");
            assertTrue(
                    engine.awaitClientClose(5, TimeUnit.SECONDS),
                    "the cancel closed the response stream under the engine handler");
        }
    }

    /** An engine refusal is the one unavailable answer, and its message never echoes the configured host. */
    @Test
    void anEngineThatRefusesTheExecBecomesTheUnavailableAnswer() throws Exception {
        try (ExecTransport engine = new ExecTransport(
                (out, stdin) -> writeFrame(out, 1, "never\n"), "{\"Running\":false,\"ExitCode\":0}", 500)) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerUnavailableException failure = assertThrows(
                        DockerUnavailableException.class,
                        () -> daemon.exec("web-1", null, List.of("true"), chunk -> {}, code -> {}, () -> false));

                assertTrue(
                        failure.getMessage().contains("exec"),
                        "the sentence names what failed: " + failure.getMessage());
                assertFalse(
                        failure.getMessage().contains("127.0.0.1"),
                        "and never echoes the configured host: " + failure.getMessage());
                assertTrue(failure.getCause() != null, "the real reason stays in the cause chain");
            }
        }
    }

    /**
     * A transport that answers the engine API in memory. Exec start is a hijacked stream in the real client,
     * so a JDK {@link HttpServer} cannot serve it; injecting {@link DockerHttpClient} is the seam that lets the
     * start handshake, stdin and cancellation be measured without a Docker daemon.
     */
    private static final class ExecTransport implements DockerHttpClient {

        private final List<String> requests = new CopyOnWriteArrayList<>();
        private final AtomicReference<String> createBody = new AtomicReference<>();
        private final CountDownLatch start = new CountDownLatch(1);
        private final CountDownLatch clientClosed = new CountDownLatch(1);
        private final ExecHandler startHandler;
        private final String inspectJson;
        private final int createStatus;

        ExecTransport(ExecHandler startHandler, String inspectJson) {
            this(startHandler, inspectJson, 200);
        }

        ExecTransport(ExecHandler startHandler, String inspectJson, int createStatus) {
            this.startHandler = startHandler;
            this.inspectJson = inspectJson;
            this.createStatus = createStatus;
        }

        @Override
        public Response execute(Request request) {
            String path = request.path();
            requests.add(request.method() + " " + path);
            if (path.contains("/containers/web-1/exec")) {
                createBody.set(new String(request.bodyBytes(), UTF_8));
                return json(createStatus, createStatus == 200 ? "{\"Id\":\"exec-1\"}" : "{}");
            }
            if (path.contains("/exec/exec-1/start")) {
                return startStream(request);
            }
            if (path.contains("/exec/exec-1/json")) {
                return json(200, inspectJson);
            }
            return json(404, "{}");
        }

        private Response startStream(Request request) {
            try {
                PipedInputStream body = new PipedInputStream(64 * 1024);
                PipedOutputStream sink = new PipedOutputStream(body);
                Thread.ofVirtual().start(() -> {
                    try (sink) {
                        startHandler.handle(sink, request.hijackedInput());
                    } catch (IOException closed) {
                        // Closing the response under the handler is how a cancel ends this stream.
                        clientClosed.countDown();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } catch (Exception failure) {
                        // The assertions live in the test; a broken fixture is reported by the missing answer.
                    }
                });
                start.countDown();
                return new FakeResponse(
                        200, Map.of("Content-Type", List.of("application/vnd.docker.raw-stream")), body, () -> {
                            // Closing the streams is enough: the handler's next write fails, and a handler
                            // blocked on stdin sees the input close that LocalExecSession.cancel performs.
                            closeQuietly(sink);
                            closeQuietly(body);
                        });
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        private static Response json(int status, String json) {
            return new FakeResponse(
                    status,
                    Map.of("Content-Type", List.of("application/json")),
                    new ByteArrayInputStream(json.getBytes(UTF_8)),
                    () -> {});
        }

        LocalDockerDaemon daemon() {
            DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                    .withDockerHost("tcp://127.0.0.1:1")
                    .build();
            return new LocalDockerDaemon(config, timeout -> this);
        }

        String createBody() {
            return createBody.get();
        }

        List<String> requests() {
            return List.copyOf(requests);
        }

        boolean awaitStart(long timeout, TimeUnit unit) throws InterruptedException {
            return start.await(timeout, unit);
        }

        boolean awaitClientClose(long timeout, TimeUnit unit) throws InterruptedException {
            return clientClosed.await(timeout, unit);
        }

        @Override
        public void close() {
            // Each response closes its own streams; the transport holds no shared resource of its own.
        }
    }

    /** One engine response, with the body and the cleanup that ends it. */
    private static final class FakeResponse implements DockerHttpClient.Response {

        private final int status;
        private final Map<String, List<String>> headers;
        private final InputStream body;
        private final Runnable onClose;

        FakeResponse(int status, Map<String, List<String>> headers, InputStream body, Runnable onClose) {
            this.status = status;
            this.headers = headers;
            this.body = body;
            this.onClose = onClose;
        }

        @Override
        public int getStatusCode() {
            return status;
        }

        @Override
        public Map<String, List<String>> getHeaders() {
            return headers;
        }

        @Override
        public InputStream getBody() {
            return body;
        }

        @Override
        public void close() {
            onClose.run();
        }
    }

    @FunctionalInterface
    private interface ExecHandler {
        void handle(OutputStream output, InputStream stdin) throws Exception;
    }

    /** Writes one Docker multiplexed frame: stream number, three zeroes, big-endian length, payload. */
    private static void writeFrame(OutputStream out, int stream, String text) throws IOException {
        byte[] payload = text.getBytes(UTF_8);
        byte[] frame = new byte[8 + payload.length];
        frame[0] = (byte) stream;
        frame[4] = (byte) (payload.length >>> 24);
        frame[5] = (byte) (payload.length >>> 16);
        frame[6] = (byte) (payload.length >>> 8);
        frame[7] = (byte) payload.length;
        System.arraycopy(payload, 0, frame, 8, payload.length);
        out.write(frame);
        out.flush();
    }

    private static void closeQuietly(Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException | RuntimeException ignored) {
            // The other side already closed it; either way nothing is reading.
        }
    }

    /** Concatenated messages of the cause chain: the adapter wraps a cancel once more than an engine failure. */
    private static String messages(Throwable failure) {
        StringBuilder chain = new StringBuilder();
        for (Throwable cursor = failure; cursor != null; cursor = cursor.getCause()) {
            chain.append(cursor.getMessage()).append(' ');
        }
        return chain.toString();
    }

    /** Writes one Docker multiplexed log frame: stream number, three zeroes, big-endian length, payload. */
    private static void writeLogFrame(HttpExchange exchange, int stream, String text) throws IOException {
        byte[] payload = text.getBytes(UTF_8);
        byte[] frame = new byte[8 + payload.length];
        frame[0] = (byte) stream;
        frame[4] = (byte) (payload.length >>> 24);
        frame[5] = (byte) (payload.length >>> 16);
        frame[6] = (byte) (payload.length >>> 8);
        frame[7] = (byte) payload.length;
        System.arraycopy(payload, 0, frame, 8, payload.length);
        exchange.getResponseBody().write(frame);
        exchange.getResponseBody().flush();
    }

    /**
     * A real HTTP endpoint for the log route. The handler owns the response headers because one case answers a
     * 500, and a followed case writes until the client closes the response under it.
     */
    private static final class LogEndpoint implements AutoCloseable {

        private final HttpServer server;
        private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        private final CountDownLatch clientClosed = new CountDownLatch(1);
        private final AtomicReference<String> requested = new AtomicReference<>();

        LogEndpoint(LogHandler handler) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/containers/", exchange -> {
                requested.set(exchange.getRequestURI().toString());
                try (exchange) {
                    handler.handle(exchange);
                } catch (IOException closed) {
                    // The followed stream ends when the client closes it; the next write is that signal.
                    clientClosed.countDown();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (Exception failure) {
                    // The assertion lives in the test; a broken fixture is reported by the missing answer.
                }
            });
            server.setExecutor(threads);
            server.start();
        }

        LocalDockerDaemon daemon() {
            DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                    .withDockerHost("tcp://127.0.0.1:" + server.getAddress().getPort())
                    .build();
            return new LocalDockerDaemon(config);
        }

        String requested() {
            return requested.get();
        }

        boolean awaitClientClose(long timeout, TimeUnit unit) throws InterruptedException {
            return clientClosed.await(timeout, unit);
        }

        @Override
        public void close() {
            server.stop(0);
            threads.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface LogHandler {
        void handle(HttpExchange exchange) throws Exception;
    }

    /** An HTTP endpoint that answers one fixed JSON document per path. */
    private static final class AnsweringEngine implements AutoCloseable {

        private final HttpServer server;

        private AnsweringEngine(HttpServer server) {
            this.server = server;
        }

        static AnsweringEngine answering(String versionJson) throws Exception {
            return answering(versionJson, Map.of());
        }

        static AnsweringEngine answering(String versionJson, Map<String, String> paths) throws Exception {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            answer(server, "/version", versionJson);
            paths.forEach((path, json) -> answer(server, path, json));
            server.start();
            return new AnsweringEngine(server);
        }

        private static void answer(HttpServer server, String path, String json) {
            byte[] body = json.getBytes(UTF_8);
            server.createContext(path, exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
        }

        LocalDockerDaemon daemon() {
            DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                    .withDockerHost("tcp://127.0.0.1:" + server.getAddress().getPort())
                    .build();
            return new LocalDockerDaemon(config);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
