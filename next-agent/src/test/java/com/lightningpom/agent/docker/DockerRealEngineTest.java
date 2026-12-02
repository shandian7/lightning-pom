package com.lightningpom.agent.docker;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerExecExit;
import java.io.IOException;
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
}
