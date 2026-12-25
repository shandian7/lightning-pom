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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The gateway tar.gz, unpacked and actually started - the half the static conformance test cannot
 * check.
 *
 * <p>{@link PackagedDeliveryConformanceTest} proves the archive carries the jar, the libraries and the
 * scripts. It cannot prove the process starts: the packaged jar is built from runtime-scope dependencies,
 * while every in-reactor Spring context test runs on Maven's classpath, so a scope mistake is green there
 * and fatal on the customer's machine. That is not hypothetical - the conformance test's own history
 * records a shipped jar without sshd or a logback provider.
 *
 * <p>This is the gateway counterpart of {@code AgentArtifactSmokeTest}, with one deliberate
 * difference: the agent smoke starts the jar in {@code target/}, while this one starts the delivered
 * archive through {@code bin/start.sh}, because the tar's layout and the scripts are part of what ships.
 *
 * <p>The cluster delivery is skipped rather than failed: its jar carries MySQL, not SQLite, so starting it
 * here would need a database this build does not provision.
 */
class AccessGatewayArtifactSmokeTest {

    private static final Duration STARTUP = Duration.ofSeconds(90);

    @Test
    void thePackagedGatewayStartsAndAnswersItsHealthProbe(@TempDir Path work) throws Exception {
        Assumptions.assumeFalse(isWindows(), "the delivered start.sh is POSIX; Windows has its own service shape");

        Path tarball = tarball();
        Path root = work.resolve("package");
        Files.createDirectories(root);
        unpack(tarball, root);

        Path release = onlyRelease(root);
        Path jar = release.resolve("app").resolve("next-access-gateway.jar");
        Assumptions.assumeTrue(
                carriesSqlite(jar),
                "this is the cluster archive (no sqlite-jdbc in BOOT-INF/lib); its start needs MySQL, so this"
                        + " standalone smoke does not apply");

        Path appHome = work.resolve("install");
        Files.createDirectories(appHome);
        Path database = work.resolve("access-gateway.db");
        Path log = work.resolve("access-gateway.log");
        int port = freePort();

        Process started = startScript(release, root, appHome, database, log, port);
        try {
            String output = new String(started.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(started.waitFor(30, TimeUnit.SECONDS), "bin/start.sh did not return: " + output);
            assertEquals(0, started.exitValue(), "bin/start.sh refused to start the package: " + output);

            awaitHealth(port, log);

            Process stopped = stopScript(release, root, appHome, database, log);
            String stopOutput = new String(stopped.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(stopped.waitFor(40, TimeUnit.SECONDS), "bin/stop.sh did not return: " + stopOutput);
            assertEquals(0, stopped.exitValue(), "bin/stop.sh could not stop the package: " + stopOutput);
        } finally {
            started.destroyForcibly();
            killFromPidFile(appHome);
        }
    }

    private static Process startScript(Path release, Path root, Path appHome, Path database, Path log, int port)
            throws IOException {
        ProcessBuilder builder = new ProcessBuilder(
                        "sh", release.resolve("bin/start.sh").toString(), "--server.port=" + port)
                .redirectErrorStream(true)
                .directory(root.toFile());
        environment(builder, appHome, database, log);
        return builder.start();
    }

    private static Process stopScript(Path release, Path root, Path appHome, Path database, Path log)
            throws IOException {
        ProcessBuilder builder = new ProcessBuilder(
                        "sh", release.resolve("bin/stop.sh").toString())
                .redirectErrorStream(true)
                .directory(root.toFile());
        environment(builder, appHome, database, log);
        return builder.start();
    }

    /** The JVM the test runs on is the JVM the package must start on; a stray LIGHTNINGPOM_* must not decide. */
    private static void environment(ProcessBuilder builder, Path appHome, Path database, Path log) {
        Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(key -> key.startsWith("LIGHTNINGPOM_"));
        environment.put("JAVA_HOME", System.getProperty("java.home"));
        environment.put("LIGHTNINGPOM_APP_HOME", appHome.toString());
        environment.put("LIGHTNINGPOM_DB", "jdbc:sqlite:" + database);
        environment.put("LIGHTNINGPOM_LOG_FILE", log.toString());
    }

    private static void awaitHealth(int port, Path log) throws InterruptedException {
        HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        URI uri = URI.create("http://127.0.0.1:" + port + "/actuator/health");
        long deadline = System.nanoTime() + STARTUP.toNanos();
        String last = "no answer";
        while (System.nanoTime() < deadline) {
            try {
                HttpResponse<String> response = client.send(
                        HttpRequest.newBuilder(uri)
                                .timeout(Duration.ofSeconds(2))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                last = response.statusCode() + " " + response.body();
                if (response.statusCode() == 200 && response.body().contains("\"status\":\"UP\"")) {
                    return;
                }
            } catch (IOException unreachable) {
                last = unreachable.getMessage();
            }
            Thread.sleep(500);
        }
        throw new AssertionError("the packaged gateway did not answer " + uri + " within " + STARTUP + "; last: " + last
                + "\nlog tail:\n" + tail(log));
    }

    private static Path tarball() throws IOException {
        Path target = PackagedDeliveryConformanceTest.matrixTarget();
        if (!Files.isDirectory(target)) {
            Assumptions.assumeTrue(false, "no next-dist/target; run `mvn -pl :next-archtests -am verify`");
        }
        List<Path> candidates;
        try (Stream<Path> files = Files.list(target)) {
            candidates = files.filter(path -> path.getFileName().toString().startsWith("lightningpom-access-gateway-"))
                    .filter(path -> path.getFileName().toString().endsWith(".tar.gz"))
                    .filter(path -> !path.getFileName().toString().endsWith("-recheck.tar.gz"))
                    .toList();
        }
        Assumptions.assumeTrue(
                candidates.size() == 1, "expected one gateway tar.gz under " + target + ", found " + candidates);
        return candidates.getFirst();
    }

    private static void unpack(Path tarball, Path root) throws IOException {
        try (InputStream raw = Files.newInputStream(tarball);
                GZIPInputStream gzip = new GZIPInputStream(raw);
                TarArchiveInputStream tar = new TarArchiveInputStream(gzip)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                Path resolved = root.resolve(entry.getName()).normalize();
                if (!resolved.startsWith(root)) {
                    throw new IOException("the archive has an entry outside its directory: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(resolved);
                    continue;
                }
                Files.createDirectories(resolved.getParent());
                try (OutputStream out = Files.newOutputStream(resolved)) {
                    tar.transferTo(out);
                }
            }
        }
    }

    private static Path onlyRelease(Path root) throws IOException {
        try (Stream<Path> top = Files.list(root)) {
            Path base = top.filter(Files::isDirectory)
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("the archive has no base directory under " + root));
            try (Stream<Path> releases = Files.list(base.resolve("releases"))) {
                return releases.filter(Files::isDirectory)
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("the archive has no release directory under " + base));
            }
        }
    }

    private static boolean carriesSqlite(Path jar) throws IOException {
        try (JarFile packed = new JarFile(jar.toFile())) {
            return packed.stream().anyMatch(entry -> entry.getName().startsWith("BOOT-INF/lib/sqlite-jdbc-"));
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void killFromPidFile(Path appHome) {
        Path pidFile = appHome.resolve("run").resolve("access-gateway.pid");
        try {
            String pid = Files.readString(pidFile).trim();
            ProcessHandle.of(Long.parseLong(pid)).ifPresent(ProcessHandle::destroyForcibly);
        } catch (IOException | NumberFormatException _) {
            // stop.sh already removed it, or the package never wrote one; nothing left to kill.
        }
    }

    private static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 40), lines.size()));
        } catch (IOException _) {
            return "no readable log at " + log;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
