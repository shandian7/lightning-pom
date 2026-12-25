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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerExecExit;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent's Docker adapter against the engine on this machine.
 *
 * <p>Every other Docker test in this module owns its socket: a JDK {@link com.sun.net.httpserver.HttpServer}
 * answers with bytes the test wrote, which proves the mapping and the failure translation but cannot prove
 * that docker-java and a real engine agree about an image, a container or an exec. This suite supplies the
 * second witness. It is opt-in through {@code -Dlightningpom.test.docker=true} because the default gates must
 * not require a daemon (and the claim it steps aside from is named in {@code ConditionalTestInventoryTest}).
 *
 * <p>The suite creates only objects named after a random UUID, removes them in {@code @AfterEach}, and never
 * writes to the host filesystem outside the build's own temporary context.
 */
class DockerRealEngineTest {

    /** The image every case starts from; a pull proves the registry path, the tag keeps the suite predictable. */
    private static final String IMAGE = System.getProperty("lightningpom.test.docker.image", "alpine:latest");

    private static final Duration ENGINE_PATIENCE = Duration.ofSeconds(30);

    @TempDir
    Path temp;

    private final List<String> containers = new CopyOnWriteArrayList<>();
    private final List<String> images = new CopyOnWriteArrayList<>();

    private LocalDockerDaemon daemon;

    @BeforeAll
    static void theEngineIsAnOptInInput() {
        assumeTrue(
                Boolean.getBoolean("lightningpom.test.docker"),
                "set -Dlightningpom.test.docker=true (tools/real-engines.sh docker) to run against a live engine");
    }

    @BeforeEach
    void openTheEngine() {
        daemon = new LocalDockerDaemon();
    }

    @AfterEach
    void removeWhatThisCaseMade() {
        for (String container : containers) {
            try {
                daemon.perform(DockerContainerAction.REMOVE, container, true);
            } catch (RuntimeException _) {
                // Already removed by the case itself, or the engine went away; the assertion below is the test.
            }
        }
        for (String image : images) {
            try {
                daemon.removeImage(image, true);
            } catch (RuntimeException _) {
                // Same reasoning as above: cleanup is best effort after the case has made its claim.
            }
        }
        daemon.close();
    }

    @Test
    void theEngineAnswersAndItsFourInventoriesAreReadable() {
        DockerDaemon.Version version = daemon.version();

        assertFalse(version.apiVersion().isBlank(), "a live engine reports the API version it speaks");
        assertFalse(version.engineVersion().isBlank(), "a live engine reports its own version");
        assertFalse(version.operatingSystem().isBlank(), "a live engine reports the operating system it runs");

        String name = "lp-inventory-" + UUID.randomUUID();
        String id = createContainer(name);

        await().atMost(ENGINE_PATIENCE)
                .untilAsserted(() -> assertTrue(
                        daemon.containers().stream()
                                .anyMatch(container -> container.id().startsWith(id)),
                        "the adapter's container list must contain the one the engine just started"));
        assertNotNull(daemon.images(), "images answer");
        assertNotNull(daemon.networks(), "networks answer");
        assertNotNull(daemon.volumes(), "volumes answer");
    }

    @Test
    void everyContainerTransitionIsAcceptedByTheEngine() {
        String name = "lp-lifecycle-" + UUID.randomUUID();
        String id = createContainer(name);

        daemon.perform(DockerContainerAction.STOP, id, false);
        awaitState(name, "exited");
        daemon.perform(DockerContainerAction.START, id, false);
        awaitState(name, "running");
        daemon.perform(DockerContainerAction.RESTART, id, false);
        awaitState(name, "running");
        daemon.perform(DockerContainerAction.PAUSE, id, false);
        awaitState(name, "paused");
        daemon.perform(DockerContainerAction.UNPAUSE, id, false);
        awaitState(name, "running");
        daemon.perform(DockerContainerAction.REMOVE, id, true);

        await().atMost(ENGINE_PATIENCE)
                .untilAsserted(() -> assertTrue(
                        daemon.containers().stream()
                                .noneMatch(container -> container.id().startsWith(id)),
                        "a removed container is gone from the engine's inventory"));
        containers.remove(id);
    }

    @Test
    void logsAndExecReachTheProcessInsideTheContainer() {
        String name = "lp-streams-" + UUID.randomUUID();
        String id = createContainer(name, "echo ready-line; sleep 300");
        awaitState(name, "running");

        List<String> logs = new CopyOnWriteArrayList<>();
        daemon.logs(id, 100, false, chunk -> logs.add(chunk.text()), () -> false);
        await().atMost(ENGINE_PATIENCE)
                .untilAsserted(() -> assertTrue(String.join("", logs).contains("ready-line"), String.join("", logs)));

        List<String> output = new CopyOnWriteArrayList<>();
        AtomicInteger exit = new AtomicInteger(Integer.MIN_VALUE);
        try (DockerDaemon.ExecSession session = daemon.exec(
                id,
                null,
                List.of("/bin/sh", "-c", "printf 'exec-line\\n'"),
                chunk -> output.add(chunk.text()),
                exit::set,
                () -> false)) {
            session.start();
        }
        assertEquals(0, exit.get(), "the exec process ran inside the container");
        assertTrue(String.join("", output).contains("exec-line"), String.join("", output));

        AtomicInteger failedExit = new AtomicInteger(Integer.MIN_VALUE);
        try (DockerDaemon.ExecSession session =
                daemon.exec(id, null, List.of("/bin/sh", "-c", "exit 7"), _ -> {}, failedExit::set, () -> false)) {
            session.start();
        }
        assertEquals(7, failedExit.get(), "the engine reports the process's own exit code, not a mapped one");
    }

    @Test
    void aCancelledExecEndsWithoutWaitingForTheProcess() throws Exception {
        String name = "lp-cancel-" + UUID.randomUUID();
        String id = createContainer(name, "sleep 300");
        awaitState(name, "running");

        AtomicInteger exit = new AtomicInteger(Integer.MIN_VALUE);
        DockerDaemon.ExecSession session =
                daemon.exec(id, null, List.of("/bin/sh", "-c", "sleep 60"), _ -> {}, exit::set, () -> false);
        Thread running = Thread.ofVirtual().start(session::start);

        Thread.sleep(500);
        long started = System.nanoTime();
        session.cancel();

        assertTrue(running.join(Duration.ofSeconds(10)), "a cancelled exec returns instead of draining the process");
        Duration waited = Duration.ofNanos(System.nanoTime() - started);
        assertTrue(waited.compareTo(Duration.ofSeconds(10)) < 0, "cancellation took " + waited);
        assertTrue(
                exit.get() == DockerExecExit.UNKNOWN_EXIT_CODE || exit.get() != 0,
                "a cancelled process must not report a successful exit: " + exit.get());
        session.close();
    }

    @Test
    void aBuildProducesAnImageTheEngineListsAndRemovalTakesItBack() throws Exception {
        Path context = Files.createDirectories(temp.resolve("context"));
        Files.writeString(context.resolve("Dockerfile"), "FROM " + IMAGE + "\nRUN echo built > /built.txt\n");
        String tag = "lightningpom-real-engine:" + UUID.randomUUID();
        images.add(tag);

        List<DockerDaemon.Progress> progress = new CopyOnWriteArrayList<>();
        String imageId = daemon.buildImage(context, "Dockerfile", tag, 10 * 60_000, progress::add, () -> false);

        assertFalse(imageId.isBlank(), "the engine names the image id it minted");
        assertFalse(progress.isEmpty(), "the engine's own build lines reached the caller");
        await().atMost(ENGINE_PATIENCE)
                .untilAsserted(() -> assertTrue(
                        daemon.images().stream()
                                .anyMatch(image -> image.repoTags().contains(tag)),
                        "the built tag is in the engine's image list"));

        daemon.removeImage(tag, true);
        await().atMost(ENGINE_PATIENCE)
                .untilAsserted(() -> assertTrue(
                        daemon.images().stream()
                                .noneMatch(image -> image.id().equals(imageId)
                                        || image.repoTags().contains(tag)),
                        "a removed image is gone from the engine's inventory"));
        images.remove(tag);
    }

    /**
     * The build's own deadline against the live engine. The fake-socket suite proves the request carries the
     * tag and the Dockerfile; only a real engine can prove that a {@code RUN} that outlives the deadline is cut
     * off at it, rather than being drained to completion while the caller has already given up. The message
     * names the deadline that was enforced, which is what separates this from a generic transport failure.
     */
    @Test
    void aBuildThatRunsPastItsDeadlineIsStopped() throws Exception {
        Path context = Files.createDirectories(temp.resolve("timeout-context"));
        Files.writeString(context.resolve("Dockerfile"), "FROM " + IMAGE + "\nRUN sleep 30\n");
        String tag = "lightningpom-real-engine-timeout:" + UUID.randomUUID();
        images.add(tag);

        long started = System.nanoTime();
        DockerUnavailableException failure = assertThrows(
                DockerUnavailableException.class,
                () -> daemon.buildImage(context, "Dockerfile", tag, 2_000, p -> {}, () -> false));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

        assertTrue(
                causes(failure).contains("ran past 2000ms"),
                "the refusal carries the deadline it enforced through the translation: " + causes(failure));
        assertTrue(
                elapsed.compareTo(Duration.ofSeconds(25)) < 0,
                "the build was cut at its deadline rather than drained to completion: " + elapsed);
    }

    /**
     * The other half of the same constant: a zero or negative deadline means "use the frame's ceiling", not
     * "stop at once". A build that finishes well inside twenty-four hours must still succeed, which is what a
     * caller that omits the deadline relies on.
     */
    @Test
    void aBuildWithNoDeadlineUsesTheCeilingAndStillFinishes() throws Exception {
        Path context = Files.createDirectories(temp.resolve("no-deadline-context"));
        Files.writeString(context.resolve("Dockerfile"), "FROM " + IMAGE + "\nRUN sleep 2\n");
        String tag = "lightningpom-real-engine-nodeadline:" + UUID.randomUUID();
        images.add(tag);

        String imageId = daemon.buildImage(context, "Dockerfile", tag, 0, p -> {}, () -> false);

        assertFalse(imageId.isBlank(), "a zero deadline means the frame's ceiling, not an immediate stop");
    }

    /**
     * A build whose socket dies halfway. The suite's other cases reach a live engine directly; this one puts a
     * loopback front in between that can lose the connection on command, so "the engine vanished mid-build" is
     * reproduced without restarting a daemon shared with everything else on the machine. What it proves is the
     * translation: an unfinished build caused by a lost socket is the unavailable answer, not a success and not
     * a swallowed failure.
     */
    @Test
    void aBuildCutOffMidwayByALostSocketIsUnavailable() throws Exception {
        Path engineSocket = engineSocket();
        assumeTrue(Files.exists(engineSocket), "no engine unix socket to front: " + engineSocket);
        Path context = Files.createDirectories(temp.resolve("sever-context"));
        Files.writeString(context.resolve("Dockerfile"), "FROM " + IMAGE + "\nRUN echo building; sleep 30\n");
        String tag = "lightningpom-real-engine-sever:" + UUID.randomUUID();
        images.add(tag);

        try (SeveringProxy proxy = SeveringProxy.fronting(engineSocket);
                LocalDockerDaemon proxied = proxiedDaemon(proxy)) {
            List<String> progress = new CopyOnWriteArrayList<>();
            AtomicReference<DockerUnavailableException> failure = new AtomicReference<>();
            Thread building = Thread.ofVirtual().start(() -> {
                try {
                    proxied.buildImage(context, "Dockerfile", tag, 60_000, p -> progress.add(p.status()), () -> false);
                } catch (DockerUnavailableException e) {
                    failure.set(e);
                }
            });

            awaitProgress(progress);
            proxy.sever();

            assertTrue(
                    building.join(Duration.ofSeconds(20)), "the build thread did not return after the socket was lost");
            assertNotNull(failure.get(), "losing the socket mid-build is the unavailable answer, not a silent success");
            assertTrue(
                    failure.get().getMessage().contains("building"),
                    "the refusal names the call that lost its engine: "
                            + failure.get().getMessage());
        }
    }

    /**
     * The exec's twin of the case above: an interactive process is attached by a stream that can be silent for
     * minutes while healthy, so the only thing that ends it early is a cancel or a lost socket. Cutting the
     * cable here proves the second one reaches the caller as the unavailable answer rather than being mistaken
     * for a process that merely went quiet.
     */
    @Test
    void anExecCutOffMidwayByALostSocketIsUnavailable() throws Exception {
        Path engineSocket = engineSocket();
        assumeTrue(Files.exists(engineSocket), "no engine unix socket to front: " + engineSocket);
        String name = "lp-exec-sever-" + UUID.randomUUID();

        try (SeveringProxy proxy = SeveringProxy.fronting(engineSocket);
                LocalDockerDaemon proxied = proxiedDaemon(proxy)) {
            // The container is made through the CLI on purpose: only the exec under measurement travels the
            // cuttable front, so what breaks is the attach and nothing about how the container came to exist.
            String id = createContainer(name, "sleep 300");
            AtomicInteger exit = new AtomicInteger(Integer.MIN_VALUE);
            AtomicReference<DockerUnavailableException> failure = new AtomicReference<>();
            DockerDaemon.ExecSession session =
                    proxied.exec(id, null, List.of("/bin/sh", "-c", "sleep 60"), chunk -> {}, exit::set, () -> false);

            Thread running = Thread.ofVirtual().start(() -> {
                try {
                    session.start();
                } catch (DockerUnavailableException e) {
                    failure.set(e);
                }
            });
            Thread.sleep(400);
            proxy.sever();

            assertTrue(running.join(Duration.ofSeconds(20)), "the exec did not return after the socket was lost");
            assertNotNull(failure.get(), "losing the socket mid-exec is the unavailable answer");
            assertTrue(
                    failure.get().getMessage().contains("exec"),
                    "the refusal names the call that lost its engine: "
                            + failure.get().getMessage());
            session.close();
        }
    }

    @Test
    void aPullTheEngineCannotSatisfyIsUnavailableRatherThanSilent() {
        String missing = "lightningpom-does-not-exist:" + UUID.randomUUID();

        DockerUnavailableException refused = assertThrows(
                DockerUnavailableException.class, () -> daemon.pullImage(missing, null, null, _ -> {}, () -> false));

        assertFalse(refused.getMessage().contains("127.0.0.1"), "the message stays free of the engine address");
    }

    @Test
    void aContainerTheEngineDoesNotHaveIsRefused() {
        String missing = "lp-missing-" + UUID.randomUUID();

        assertThrows(
                DockerUnavailableException.class, () -> daemon.perform(DockerContainerAction.START, missing, false));
    }

    private String createContainer(String name) {
        return createContainer(name, "sleep 300");
    }

    /** Starts one detached container through the CLI, because the port deliberately has no create verb. */
    private String createContainer(String name, String command) {
        String id = docker("run", "-d", "--name", name, "--entrypoint", "/bin/sh", IMAGE, "-c", command)
                .strip();
        assertFalse(id.isBlank(), "docker run printed the new container id");
        containers.add(id);
        return id;
    }

    private void awaitState(String name, String state) {
        await().atMost(ENGINE_PATIENCE)
                .untilAsserted(() -> assertEquals(
                        state,
                        docker("inspect", "--format", "{{.State.Status}}", name).strip(),
                        name));
    }

    private static String docker(String... arguments) {
        List<String> command = new ArrayList<>();
        command.add("docker");
        command.addAll(List.of(arguments));
        try {
            Process process =
                    new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "docker " + arguments[0] + " did not finish");
            assertEquals(0, process.exitValue(), "docker " + arguments[0] + " failed: " + output);
            return output;
        } catch (IOException e) {
            throw new IllegalStateException("the docker CLI could not be started", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the docker CLI", e);
        }
    }

    /**
     * Where the live engine's socket is: the daemon this suite already talks to, named the same way
     * docker-java names it, so the front connects to the same engine the direct cases use.
     */
    private static Path engineSocket() {
        String host = System.getenv("DOCKER_HOST");
        if (host != null && host.startsWith("unix://")) {
            return Path.of(host.substring("unix://".length()));
        }
        return Path.of("/var/run/docker.sock");
    }

    /** A daemon pointed at the proxy rather than at the engine, through the same seam the fake suite uses. */
    private static LocalDockerDaemon proxiedDaemon(SeveringProxy proxy) {
        DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                .withDockerHost("tcp://127.0.0.1:" + proxy.address().getPort())
                .build();
        return new LocalDockerDaemon(config);
    }

    /** Waits until the engine's own build lines have reached the caller, which is the signal to cut the cable. */
    private static void awaitProgress(List<String> progress) {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            if (!progress.isEmpty()) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Every message in the cause chain: the adapter's own answer is the outer frame, the reason is inside it. */
    private static String causes(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            text.append(current.getMessage()).append(' ');
        }
        return text.toString();
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception _) {
            // The peer already closed it, or the cable was just cut; either way nothing is copying.
        }
    }

    /**
     * A loopback TCP front for the engine's unix socket that severs every connection on command.
     *
     * <p>The engine stays real and untouched; only the path to it is cut, which is exactly the fault a build
     * or exec on a disappearing daemon meets. Each accepted connection is bridged to a freshly opened engine
     * socket by two copy threads, so the bridge carries the engine's own framed stream unchanged and loses it
     * the moment {@link #sever()} runs.
     */
    private static final class SeveringProxy implements AutoCloseable {

        private final ServerSocket server;
        private final UnixDomainSocketAddress target;
        private final List<Socket> accepted = new CopyOnWriteArrayList<>();
        private volatile boolean severed;

        private SeveringProxy(ServerSocket server, UnixDomainSocketAddress target) {
            this.server = server;
            this.target = target;
            Thread.ofVirtual().name("engine-proxy-accept-", 0).start(this::acceptLoop);
        }

        static SeveringProxy fronting(Path unixSocket) throws IOException {
            ServerSocket server = new ServerSocket();
            server.bind(new InetSocketAddress("127.0.0.1", 0));
            return new SeveringProxy(server, UnixDomainSocketAddress.of(unixSocket));
        }

        InetSocketAddress address() {
            return (InetSocketAddress) server.getLocalSocketAddress();
        }

        void sever() {
            severed = true;
            for (Socket socket : accepted) {
                closeQuietly(socket);
            }
            closeQuietly(server);
        }

        @Override
        public void close() {
            sever();
        }

        private void acceptLoop() {
            while (!severed) {
                try {
                    Socket socket = server.accept();
                    if (severed) {
                        closeQuietly(socket);
                        return;
                    }
                    accepted.add(socket);
                    Thread.ofVirtual().name("engine-proxy-pump-", 0).start(() -> pump(socket));
                } catch (IOException _) {
                    return;
                }
            }
        }

        private void pump(Socket front) {
            try (front;
                    SocketChannel back = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                back.connect(target);
                InputStream frontIn = front.getInputStream();
                OutputStream frontOut = front.getOutputStream();
                InputStream backIn = Channels.newInputStream(back);
                OutputStream backOut = Channels.newOutputStream(back);
                Thread upstream = Thread.ofVirtual().name("engine-proxy-up-", 0).start(() -> copy(frontIn, backOut));
                copy(backIn, frontOut);
                upstream.join(Duration.ofSeconds(2).toMillis());
            } catch (IOException | InterruptedException _) {
                closeQuietly(front);
            }
        }

        private static void copy(InputStream in, OutputStream out) {
            byte[] buffer = new byte[8_192];
            try {
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    out.write(buffer, 0, read);
                    out.flush();
                }
            } catch (IOException _) {
                // The cable was cut or the peer closed; the copy ends, which is the point.
            }
        }
    }
}
