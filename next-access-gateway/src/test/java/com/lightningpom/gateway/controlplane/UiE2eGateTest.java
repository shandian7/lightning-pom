package com.lightningpom.gateway.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The console's browser claims, run by the frontend gate rather than by a script outside the build.
 *
 * <p>This is the one Java test that needs a browser and Node, so it is skipped by the two full
 * delivery gates and switched on by the {@code ui-tests} profile's surefire properties. There is no
 * {@code @SpringBootTest} here: a JUnit extension would boot the context before the assumption could
 * step aside, and the cluster gate's classpath carries Nacos configuration that a default-profile
 * context refuses to start with. Booting the application inside the test method keeps the skip
 * before any context exists.
 *
 * <p>The control plane is a real one on a random port, with a real SQLite database in a temporary
 * directory and the committed static slot on its classpath; the browser is the headless Chrome the
 * e2e support module starts. The four {@code ui/e2e} suites are the gate: console, accessibility, role
 * editor and - when an SSH endpoint is supplied, as CI does - the terminal. {@code
 * LIGHTNINGPOM_E2E_REQUIRED=1} turns a missing browser or missing credentials into a failure, because
 * a skip would let this gate go green without asking anything.
 */
class UiE2eGateTest {

    private static final String LOGIN = "ui_e2e_admin";
    private static final String PASSWORD = "ui-e2e-secret-long";
    private static final int NODE_TIMEOUT_SECONDS = 300;

    @Test
    void theConsoleIsDrivenByARealBrowserAgainstThisControlPlane() throws Exception {
        assumeTrue(
                Boolean.getBoolean("lightningpom.ui.e2e"),
                "the console gate runs under `-P standalone,ui-tests`; the four default gates have no browser");

        Path ui = repositoryRoot().resolve("ui");
        Path work = Files.createTempDirectory("lightningpom-ui-e2e-");
        Path database = work.resolve("ui-e2e.db");
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(ControlPlaneApplication.class)
                .run(
                        "--spring.datasource.url=jdbc:sqlite:" + database,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD,
                        // The edit chain drives the graph editor workbench; the feature bit is off unless
                        // asked for, and without it the edit modal hides the canvas the gate asserts on.
                        "--lightningpom.pipeline.graph-editor.enabled=true",
                        "--server.port=0",
                        "--logging.level.root=WARN")) {
            Integer port = context.getEnvironment().getProperty("local.server.port", Integer.class);
            assertNotNull(port, "the control plane did not publish the port it listened on");
            String output = runBrowserGate(ui, port);
            assertTrue(
                    output.contains("# skipped 0"),
                    () -> "the browser gate skipped a case instead of asking it; output:\n" + tail(output));
            assertTrue(
                    output.contains("# pass 6"),
                    () -> "the core browser gate did not report six passing cases; output:\n" + tail(output));
            assertTrue(
                    output.contains("# fail 0"),
                    () -> "the core browser gate did not report a clean run; output:\n" + tail(output));

            String a11y = runNodeSuite(ui, port, "e2e/a11y.e2e.mjs", "# pass 9");
            assertTrue(a11y.contains("# fail 0"), () -> "the axe gate reported a violation; output:\n" + tail(a11y));
            String roles = runNodeSuite(ui, port, "e2e/role-editor.e2e.mjs", "# pass 2");
            assertTrue(
                    roles.contains("# fail 0"), () -> "the role editor browser chain failed; output:\n" + tail(roles));

            // The terminal case is the fourth browser suite. It needs an SSH endpoint, which CI supplies
            // as a service container; a local browser gate without one runs the other three and says so
            // rather than reporting a skip inside a required suite.
            if (System.getenv("LIGHTNINGPOM_E2E_SSH_HOST") != null) {
                String terminal = runNodeSuite(ui, port, "e2e/terminal.e2e.mjs", "# pass 1");
                assertTrue(
                        terminal.contains("# fail 0"),
                        () -> "the terminal browser chain failed; output:\n" + tail(terminal));
            }
        } finally {
            deleteRecursively(work);
        }
    }

    /**
     * The gate is the Node test runner, not a second implementation: the same file a developer runs by
     * hand executes here, with the control plane handed to it and its own headless Chrome launched.
     */
    private static String runBrowserGate(Path ui, int port) throws IOException, InterruptedException {
        return runNodeSuite(ui, port, "e2e/console.e2e.mjs", "# pass 6");
    }

    private static String runNodeSuite(Path ui, int port, String file, String expectedPass)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("node", "--test", "--test-reporter=tap", file);
        builder.directory(ui.toFile());
        builder.redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        environment.put("LIGHTNINGPOM_E2E_BASE", "http://127.0.0.1:" + port);
        environment.put("LIGHTNINGPOM_E2E_LOGIN", LOGIN);
        environment.put("LIGHTNINGPOM_E2E_PASSWORD", PASSWORD);
        environment.put("LIGHTNINGPOM_E2E_REQUIRED", "1");
        // Empty disables attaching to an operator's Chrome: this gate must drive the browser it launches.
        environment.put("LIGHTNINGPOM_E2E_CDP", "");

        Process process = builder.start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread pump = Thread.ofPlatform().name("ui-e2e-output").daemon().start(() -> {
            try (InputStream in = process.getInputStream()) {
                in.transferTo(output);
            } catch (IOException _) {
                // The exit code and the output collected so far are what the failure message uses.
            }
        });

        boolean finished = process.waitFor(NODE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!finished) {
            // node alone is not the tree: Playwright's browser is a child, and SIGKILLing the parent skips its
            // exit handlers, which is how a timed-out run leaves an orphan headless Chrome behind.
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            process.waitFor(10, TimeUnit.SECONDS);
        }
        pump.join(TimeUnit.SECONDS.toMillis(10));
        String text = output.toString(StandardCharsets.UTF_8);
        assertTrue(
                finished,
                () -> "the browser gate did not finish within " + NODE_TIMEOUT_SECONDS + "s; output:\n" + tail(text));
        assertEquals(0, process.exitValue(), () -> file + " answered red; output:\n" + tail(text));
        assertTrue(text.contains("# skipped 0"), () -> file + " skipped a required case; output:\n" + tail(text));
        assertTrue(
                text.contains(expectedPass),
                () -> file + " did not report " + expectedPass + "; output:\n" + tail(text));
        return text;
    }

    private static Path repositoryRoot() {
        Path here = Path.of(System.getProperty("user.dir"));
        Path root = Files.isDirectory(here.resolve("next-core")) ? here : here.getParent();
        assertTrue(root != null && Files.isDirectory(root), "cannot locate the repository root from " + here);
        return root;
    }

    private static String tail(String output) {
        int keep = 8_000;
        return output.length() <= keep ? output : output.substring(output.length() - keep);
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException _) {
                    // A leftover temporary file is not a test failure; the directory is under java.io.tmpdir,
                    // so `mvn clean` does not reach it and this walk is the only cleanup there is.
                }
            });
        }
    }
}
