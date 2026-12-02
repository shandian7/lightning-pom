package com.lightningpom.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.credential.AgentKeyStore;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The shipped entry point.
 *
 * <p>{@code main} only installs logging and exits with what {@link RunnerApplication#run} returns, so that
 * kernel is what these cases drive. The refusal path checks the operator-facing half (stderr plus status 2);
 * the accepted path proves the parsed command really starts a daemon - the greeting arrives - before the
 * test interrupts it. The daemon's own loop is covered in detail by {@link RunnerDaemonTest}, and the option
 * grammar by {@code RunnerSettingsTest}.
 */
class RunnerApplicationTest {

    @TempDir
    Path work;

    @Test
    void aMissingServerIsRefusedOnStderrWithExitCodeTwo() {
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            int code = RunnerApplication.run(new String[0], Map.of());
            assertEquals(2, code, "a refused start must be visible as a non-zero exit");
        } finally {
            System.setErr(original);
        }
        assertTrue(
                captured.toString(StandardCharsets.UTF_8).contains("--server"),
                "the refusal names the option the operator forgot");
    }

    @Test
    void anAcceptedStartRunsTheDaemonUntilItIsInterrupted() throws Exception {
        Path data = work.resolve("app-data");
        AgentKeyStore.AgentIdentity identity = new AgentKeyStore(data).loadOrGenerate();
        new AgentKeyStore(data).markEnrolled(identity);

        FakeControlPlane plane = FakeControlPlane.start(200);
        AtomicReference<Integer> status = new AtomicReference<>();
        Thread runner = Thread.ofPlatform()
                .name("runner-app-under-test")
                .daemon()
                .start(() -> status.set(RunnerApplication.run(
                        new String[] {"--server=" + plane.sessionEndpoint(), "--name=build-app", "--data=" + data},
                        Map.of())));
        try {
            assertEquals(
                    "build-app",
                    plane.awaitHello(Duration.ofSeconds(20)).agentName(),
                    "the parsed command reached the fake control plane");
        } finally {
            runner.interrupt();
            runner.join(Duration.ofSeconds(20).toMillis());
            plane.close();
        }
    }
}
