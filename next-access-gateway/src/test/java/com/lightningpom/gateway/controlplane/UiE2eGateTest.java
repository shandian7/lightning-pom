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
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The console's browser claims, run by the frontend gate rather than by a script outside the build.
 *
 * <p>Since the split into eight services, the edge process no longer owns {@code /api/v1/login}, the
 * transfer routes or the terminal socket: they belong to identity-access, asset-operations and the other
 * services behind the gateway's proxy. A single in-process {@code ControlPlaneApplication} therefore cannot
 * host this suite - it answered 404/500 to every API call and left the console on its sign-in card. The gate
 * drives a real composed delivery instead, handed to it through {@code LIGHTNINGPOM_E2E_BASE}; {@code
 * tools/real-engines.sh} starts {@code compose.yaml} when the variable is not already set.
 *
 * <p>The four {@code ui/e2e} suites are the gate: console, accessibility, role editor and - when an SSH
 * endpoint is supplied, as CI does - the terminal. {@code LIGHTNINGPOM_E2E_REQUIRED=1} turns a missing
 * browser or missing credentials into a failure, because a skip would let this gate go green without asking
 * anything.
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

        String base = System.getenv("LIGHTNINGPOM_E2E_BASE");
        assertNotNull(
                base,
                "the browser gate needs a running composed delivery: set LIGHTNINGPOM_E2E_BASE to a"
                        + " compose.yaml gateway (tools/real-engines.sh browser does this for you)");
        Path ui = repositoryRoot().resolve("ui");

        String output = runBrowserGate(ui, base);
        assertTrue(
                output.contains("# skipped 0"),
                () -> "the browser gate skipped a case instead of asking it; output:\n" + tail(output));
        assertTrue(
                output.contains("# pass 6"),
                () -> "the core browser gate did not report six passing cases; output:\n" + tail(output));
        assertTrue(
                output.contains("# fail 0"),
                () -> "the core browser gate did not report a clean run; output:\n" + tail(output));

        String a11y = runNodeSuite(ui, base, "e2e/a11y.e2e.mjs", "# pass 10");
        assertTrue(a11y.contains("# fail 0"), () -> "the axe gate reported a violation; output:\n" + tail(a11y));
        String roles = runNodeSuite(ui, base, "e2e/role-editor.e2e.mjs", "# pass 2");
        assertTrue(roles.contains("# fail 0"), () -> "the role editor browser chain failed; output:\n" + tail(roles));

        // The terminal case is the fourth browser suite. It needs an SSH endpoint reachable from inside the
        // compose network (host.docker.internal on a local daemon), which CI supplies as a service container.
        if (System.getenv("LIGHTNINGPOM_E2E_SSH_HOST") != null) {
            String terminal = runNodeSuite(ui, base, "e2e/terminal.e2e.mjs", "# pass 1");
            assertTrue(
                    terminal.contains("# fail 0"),
                    () -> "the terminal browser chain failed; output:\n" + tail(terminal));
        }
    }

    /**
     * The gate is the Node test runner, not a second implementation: the same file a developer runs by
     * hand executes here, against the composed delivery the caller supplied.
     */
    private static String runBrowserGate(Path ui, String base) throws IOException, InterruptedException {
        return runNodeSuite(ui, base, "e2e/console.e2e.mjs", "# pass 6");
    }

    private static String runNodeSuite(Path ui, String base, String file, String expectedPass)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("node", "--test", "--test-reporter=tap", file);
        builder.directory(ui.toFile());
        builder.redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        environment.put("LIGHTNINGPOM_E2E_BASE", base);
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
        Path root = here.getParent();
        assertTrue(
                root != null && Files.isDirectory(root.resolve("ui")),
                "cannot locate the repository root from " + here);
        return root;
    }

    private static String tail(String output) {
        int keep = 8_000;
        return output.length() <= keep ? output : output.substring(output.length() - keep);
    }
}
