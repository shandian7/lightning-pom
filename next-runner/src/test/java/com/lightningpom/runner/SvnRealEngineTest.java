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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.build.BuildOutcome;
import com.lightningpom.core.build.SvnBuildJob;
import com.lightningpom.core.build.SvnInfoJob;
import com.lightningpom.core.port.BuildDaemon.Output;
import com.lightningpom.protocol.BuildLogStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The runner's SVN path against a real client, a real repository and a real {@code svn://} server.
 *
 * <p>{@code SystemBuildDaemonTest} stands a shell script in front of the daemon so the credential and
 * argument-vector rules can be read directly; that witness cannot prove the checkout, the revision read-back
 * or the failure classification agree with Subversion's own client. This suite supplies the second witness:
 * {@code svnadmin} creates a repository, {@code svnserve} serves it on loopback, and the production daemon
 * checks it out. It is opt-in through the visible assumption below when the three tools are absent, and the
 * claim it defers is recorded in {@code ConditionalTestInventoryTest}.
 */
class SvnRealEngineTest {

    private static final Duration SERVER_PATIENCE = Duration.ofSeconds(20);

    @TempDir
    static Path temp;

    private static TunnelBridge server;
    private static String url;
    private static String revision;

    @BeforeAll
    static void startARealSvnServer() throws Exception {
        assumeTrue(
                commandAnswers("svn", "--version", "--quiet")
                        && commandAnswers("svnadmin", "--version", "--quiet")
                        && commandAnswers("svnserve", "--version", "--quiet"),
                "svn, svnadmin and svnserve are the engine this suite measures; install Subversion to run it");

        Path repositories = Files.createDirectories(temp.resolve("repositories"));
        Path repository = repositories.resolve("acme");
        run(temp, "svnadmin", "create", repository.toString());
        Files.writeString(repository.resolve("conf/svnserve.conf"), """
                [general]
                anon-access = write
                auth-access = write
                realm = lightningpom-real-engine
                """);

        server = TunnelBridge.open(repositories);
        url = "svn://127.0.0.1:" + server.port() + "/acme";
        awaitServer();

        Path seed = Files.createDirectories(temp.resolve("seed"));
        Files.writeString(seed.resolve("hello.txt"), "real subversion\n");
        run(temp, "svn", "import", "--non-interactive", seed.toString(), url, "-m", "initial");
        revision = run(temp, "svn", "info", "--show-item", "revision", url).strip();
        assertEquals("1", revision, "the imported tree is the repository's first revision");
    }

    @AfterAll
    static void stopTheServer() {
        if (server != null) {
            server.close();
        }
    }

    /**
     * A loopback svn:// endpoint that speaks each accepted connection through its own
     * {@code svnserve --tunnel} process.
     *
     * <p>Daemon-mode svnserve forks a child for every connection; on hosts where a forked child cannot call
     * CoreFoundation that child dies before answering and the client reports a severed connection. Tunnel
     * mode handles one connection without forking, so a small bridge gives the suite a stable server that
     * still speaks the real protocol. Keeping the listening socket bound also removes the probe-and-release
     * port race the daemon launch needed.
     */
    private static final class TunnelBridge {

        private final ServerSocket server;
        private final Path repositories;
        private final List<Process> tunnels = new CopyOnWriteArrayList<>();
        private final List<Socket> accepted = new CopyOnWriteArrayList<>();
        private volatile boolean closed;

        private TunnelBridge(ServerSocket server, Path repositories) {
            this.server = server;
            this.repositories = repositories;
            Thread.ofVirtual().name("svn-bridge-accept-", 0).start(this::acceptLoop);
        }

        static TunnelBridge open(Path repositories) throws IOException {
            ServerSocket server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress("127.0.0.1", 0));
            return new TunnelBridge(server, repositories);
        }

        int port() {
            return server.getLocalPort();
        }

        private void acceptLoop() {
            while (!closed) {
                try {
                    Socket client = server.accept();
                    accepted.add(client);
                    Thread.ofVirtual().name("svn-bridge-connection-", 0).start(() -> bridge(client));
                } catch (IOException failure) {
                    if (!closed) {
                        System.getLogger(SvnRealEngineTest.class.getName())
                                .log(System.Logger.Level.WARNING, "svn bridge accept failed", failure);
                    }
                    return;
                }
            }
        }

        private void bridge(Socket client) {
            Process tunnel = null;
            try {
                tunnel = new ProcessBuilder("svnserve", "-t", "-r", repositories.toString()).start();
                tunnels.add(tunnel);
                Process process = tunnel;
                Thread toServer = Thread.ofVirtual()
                        .name("svn-bridge-client-", 0)
                        .start(() -> {
                            try {
                                pump(client.getInputStream(), process.getOutputStream());
                                process.getOutputStream().close();
                            } catch (IOException failure) {
                                // The client closing first ends this direction; the reply side sees the same EOF.
                                System.getLogger(SvnRealEngineTest.class.getName())
                                        .log(System.Logger.Level.DEBUG, "svn bridge client side ended", failure);
                            }
                        });
                pump(process.getInputStream(), client.getOutputStream());
                client.shutdownOutput();
                toServer.join();
                process.waitFor(10, TimeUnit.SECONDS);
            } catch (IOException failure) {
                // A client that goes away early (for example the readiness probe) is not a bridge failure.
                System.getLogger(SvnRealEngineTest.class.getName())
                        .log(System.Logger.Level.DEBUG, "svn bridge connection ended", failure);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                if (tunnel != null) {
                    tunnel.destroyForcibly();
                }
                try {
                    client.close();
                } catch (IOException failure) {
                    System.getLogger(SvnRealEngineTest.class.getName())
                            .log(System.Logger.Level.DEBUG, "svn bridge client close failed", failure);
                }
            }
        }

        private static void pump(InputStream in, OutputStream out) throws IOException {
            byte[] buffer = new byte[8_192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                out.flush();
            }
        }

        void close() {
            closed = true;
            try {
                server.close();
            } catch (IOException failure) {
                System.getLogger(SvnRealEngineTest.class.getName())
                        .log(System.Logger.Level.DEBUG, "svn bridge close failed", failure);
            }
            accepted.forEach(socket -> {
                try {
                    socket.close();
                } catch (IOException failure) {
                    System.getLogger(SvnRealEngineTest.class.getName())
                            .log(System.Logger.Level.DEBUG, "svn bridge socket close failed", failure);
                }
            });
            tunnels.forEach(Process::destroyForcibly);
        }
    }

    @Test
    void aBuildChecksOutTheRepositoryRunsTheCommandAndCollectsTheArtifact() throws Exception {
        String configId = UUID.randomUUID().toString();
        Recorder output = new Recorder();
        Path buildRoot = temp.resolve("build-checkout");
        SystemBuildDaemon daemon = daemon(buildRoot);

        BuildOutcome outcome = daemon.runSvn(
                new SvnBuildJob(
                        configId,
                        1,
                        url,
                        "HEAD",
                        null,
                        null,
                        null,
                        "cp hello.txt built.txt",
                        60_000,
                        null,
                        List.of("built.txt"),
                        0,
                        null),
                output,
                () -> false);

        assertEquals(0, outcome.exitCode(), output.joined());
        assertEquals(revision, outcome.sourceRevision(), "the revision is the server's, not a local guess");
        assertTrue(
                output.joined().contains("Checked out revision " + revision),
                "the operator's evidence is the client's own line: " + output.joined());
        assertTrue(
                Files.exists(buildRoot.resolve(configId).resolve("1/source/built.txt")),
                "the command ran inside the checkout");
        assertTrue(
                Files.exists(
                        temp.resolve("artifacts").resolve(configId).resolve("1").resolve(BuildArtifacts.MANIFEST_NAME)),
                "the declared artifact is in the release layout");
    }

    @Test
    void theSameRevisionAsTheLastSuccessfulRunSkipsTheCommand() throws Exception {
        String configId = UUID.randomUUID().toString();
        Path buildRoot = temp.resolve("build-skip");
        SystemBuildDaemon daemon = daemon(buildRoot);

        BuildOutcome outcome = daemon.runSvn(
                new SvnBuildJob(
                        configId,
                        1,
                        url,
                        "HEAD",
                        null,
                        null,
                        null,
                        "printf ran > ran.txt",
                        60_000,
                        revision,
                        List.of(),
                        0,
                        null),
                new Recorder(),
                () -> false);

        assertTrue(outcome.skipped(), "the checkout's revision equals the expected one");
        assertNull(outcome.exitCode(), "a skipped build ran no command");
        assertEquals(revision, outcome.sourceRevision());
        assertFalse(
                Files.exists(buildRoot.resolve(configId).resolve("1/source/ran.txt")),
                "the command did not run, so its file was not written");
    }

    @Test
    void thePollReadsTheServersRevisionAndLeavesNoWorkspace() throws Exception {
        Path buildRoot = temp.resolve("build-poll");
        SystemBuildDaemon daemon = daemon(buildRoot);

        String answer = daemon.svnRevision(new SvnInfoJob(url, "HEAD", null, null, null, null, 10_000));

        assertEquals(revision, answer);
        try (var left = Files.list(buildRoot)) {
            assertEquals(0, left.count(), "the poll removes its own temporary directory");
        }
    }

    @Test
    void anUnreachableServerIsUnavailableRatherThanAGenericFailure() throws Exception {
        SystemBuildDaemon daemon = daemon();
        int closedPort = freePort();

        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.svnRevision(new SvnInfoJob(
                        "svn://127.0.0.1:" + closedPort + "/acme", "HEAD", null, null, null, null, 10_000)));

        assertEquals(
                SvnFailureClassifier.UNAVAILABLE,
                failure.reason(),
                "the client's own error code is what separates a dead host from a refused credential");
    }

    /**
     * The same loss, but while the checkout is already under way. The case above refuses before the client
     * has asked anything; this one puts a loopback front in front of the very server this suite started and
     * cuts it the moment the server's answer begins, which is the fault a long checkout meets when the engine
     * disappears mid-transfer. What it proves is the classification: the client's own error code still names
     * reachability, so an operator is not left with a generic failure.
     */
    @Test
    void aCheckoutCutOffMidwayIsUnavailableRatherThanAGenericFailure() throws Exception {
        try (SeveringProxy proxy = SeveringProxy.fronting(portOf(url))) {
            String proxied = "svn://127.0.0.1:" + proxy.port() + "/acme";
            SystemBuildDaemon daemon = daemon();
            AtomicReference<BuildFailedException> failure = new AtomicReference<>();
            Thread building = Thread.ofVirtual().start(() -> {
                try {
                    daemon.runSvn(
                            new SvnBuildJob(
                                    UUID.randomUUID().toString(),
                                    1,
                                    proxied,
                                    "HEAD",
                                    null,
                                    null,
                                    null,
                                    "true",
                                    60_000,
                                    null,
                                    List.of(),
                                    0,
                                    null),
                            new Recorder(),
                            () -> false);
                } catch (BuildFailedException e) {
                    failure.set(e);
                }
            });

            assertTrue(building.join(Duration.ofSeconds(30)), "the checkout did not return");
            assertNotNull(failure.get(), "losing the socket mid-checkout must fail the build");
            assertEquals(
                    SvnFailureClassifier.UNAVAILABLE,
                    failure.get().reason(),
                    "the client's own error code names reachability: "
                            + failure.get().getMessage());
        }
    }

    @Test
    void aCancelledBuildStopsBeforeItChecksAnythingOut() {
        SystemBuildDaemon daemon = daemon();

        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.runSvn(
                        new SvnBuildJob(UUID.randomUUID().toString(), 1, url, "HEAD", null, null, null, "true", 60_000),
                        new Recorder(),
                        () -> true));

        assertEquals("CANCELLED", failure.reason());
    }

    @Test
    void aCommandThatRunsPastItsDeadlineIsTimedOut() {
        SystemBuildDaemon daemon = daemon();
        long started = System.nanoTime();

        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.runSvn(
                        new SvnBuildJob(
                                UUID.randomUUID().toString(), 1, url, "HEAD", null, null, null, "sleep 30", 3_000),
                        new Recorder(),
                        () -> false));

        assertEquals("TIMED_OUT", failure.reason());
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
        assertTrue(elapsed.compareTo(Duration.ofSeconds(20)) < 0, "the deadline ended the process: " + elapsed);
    }

    private static SystemBuildDaemon daemon() {
        return daemon(temp.resolve("build"));
    }

    private static SystemBuildDaemon daemon(Path buildRoot) {
        return new SystemBuildDaemon(buildRoot, "git", null, "svn", true);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void awaitServer() throws Exception {
        long deadline = System.nanoTime() + SERVER_PATIENCE.toNanos();
        while (System.nanoTime() < deadline) {
            try (Socket ignored = new Socket("127.0.0.1", portOf(url))) {
                return;
            } catch (IOException _) {
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("svnserve did not accept a connection at " + url);
    }

    private static int portOf(String value) {
        String authority = value.substring("svn://".length());
        return Integer.parseInt(authority.substring(authority.lastIndexOf(':') + 1, authority.indexOf('/')));
    }

    private static boolean commandAnswers(String... command) {
        try {
            Process process =
                    new ProcessBuilder(command).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException _) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String run(Path directory, String... command) throws Exception {
        Process process = new ProcessBuilder(command)
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), command[0] + " did not finish");
        assertEquals(0, process.exitValue(), command[0] + " failed: " + output);
        return output;
    }

    /**
     * A loopback TCP front for the real {@code svnserve} that severs every connection once the server's
     * answer starts arriving.
     *
     * <p>The server is the same process this suite starts; only the path to it is cut. Each accepted
     * connection is bridged by two copy threads, and the server-to-client direction trips {@link #sever()}
     * after its first chunk, so the client is holding a half-delivered response when the cable goes.
     */
    private static final class SeveringProxy implements AutoCloseable {

        private final ServerSocket server;
        private final InetSocketAddress target;
        private final List<Socket> accepted = new CopyOnWriteArrayList<>();
        private volatile boolean severed;

        private SeveringProxy(ServerSocket server, InetSocketAddress target) {
            this.server = server;
            this.target = target;
            Thread.ofVirtual().name("svn-proxy-accept-", 0).start(this::acceptLoop);
        }

        static SeveringProxy fronting(int port) throws IOException {
            ServerSocket server = new ServerSocket();
            server.bind(new InetSocketAddress("127.0.0.1", 0));
            return new SeveringProxy(server, new InetSocketAddress("127.0.0.1", port));
        }

        int port() {
            return server.getLocalPort();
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
                    Thread.ofVirtual().name("svn-proxy-pump-", 0).start(() -> pump(socket));
                } catch (IOException _) {
                    return;
                }
            }
        }

        private void pump(Socket front) {
            try (front;
                    Socket back = new Socket()) {
                back.connect(target);
                InputStream frontIn = front.getInputStream();
                OutputStream frontOut = front.getOutputStream();
                InputStream backIn = back.getInputStream();
                OutputStream backOut = back.getOutputStream();
                Thread upstream = Thread.ofVirtual().name("svn-proxy-up-", 0).start(() -> copy(frontIn, backOut, null));
                copy(backIn, frontOut, this::sever);
                upstream.join(Duration.ofSeconds(2));
            } catch (IOException | InterruptedException _) {
                closeQuietly(front);
            }
        }

        private static void copy(InputStream in, OutputStream out, Runnable afterFirstChunk) {
            byte[] buffer = new byte[8_192];
            try {
                boolean first = true;
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (first) {
                        first = false;
                        if (afterFirstChunk != null) {
                            afterFirstChunk.run();
                        }
                    }
                    out.write(buffer, 0, read);
                    out.flush();
                }
            } catch (IOException _) {
                // The cable was cut or the peer closed; the copy ends, which is the point.
            }
        }

        private static void closeQuietly(AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception _) {
                // Already closed, or just cut; nothing is copying either way.
            }
        }
    }

    private static final class Recorder implements Output {
        private final List<String> lines = new ArrayList<>();

        @Override
        public void line(BuildLogStream stream, String text) {
            synchronized (lines) {
                lines.add(stream + ":" + text);
            }
        }

        private String joined() {
            synchronized (lines) {
                return String.join("", lines);
            }
        }
    }
}
