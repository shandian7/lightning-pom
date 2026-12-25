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
package com.lightningpom.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.session.SessionPaths;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The agent is software somebody has to install on a machine, so this asks the only question that matters
 * about that installation: does the jar this module builds run by itself?
 *
 * <p>It did not. The manifest named a main class and nothing about the classes that main class needs, so
 * {@code java -jar next-agent.jar} died on a missing dependency and the only way to start an agent was a
 * hand-assembled classpath — a trap that cost a wasted experiment run before it was written down. A unit
 * test cannot see that gap, because a test runs on Maven's classpath, not on the one the artifact declares.
 *
 * <p>These run in a separate surefire execution bound to {@code verify}, because they need the jar this
 * module packages: before that phase there is nothing to start.
 */
class AgentArtifactSmokeTest {

    private static final Path TARGET = Path.of("target");

    @Test
    void theShippedJarStartsAndRefusesToGuessItsControlPlane() throws Exception {
        Process started = launch(List.of(), AgentSettings.SERVER_OPTION, AgentSettings.NAME_OPTION);
        try {
            String output = drain(started);
            assertEquals(
                    2,
                    started.exitValue(),
                    "an agent with nothing to talk to should stop at its arguments, not at a class loader;"
                            + " output was: " + output);
            assertTrue(
                    output.contains("required"),
                    "and say what is missing, on the console a human is reading: " + output);
        } finally {
            started.destroy();
        }
    }

    /**
     * The manifest's {@code Class-Path} is a promise about files that have to travel with the jar. Checked
     * in both directions, because each one rots on its own: a dependency added without staging its jar
     * gives an agent that cannot start, and a stale jar left in the directory gives a distribution that
     * ships something nothing loads.
     */
    @Test
    void everyJarTheManifestPromisesTravelsBesideIt() throws Exception {
        List<String> declared = manifestClassPath();
        assertTrue(
                declared.size() > 1,
                "a runtime classpath of one entry cannot be the agent's whole dependency set: " + declared);

        for (String entry : declared) {
            assertTrue(
                    Files.isRegularFile(TARGET.resolve(entry)),
                    "the manifest names " + entry + " which is not in target/ next to the jar");
        }

        List<String> staged = stagedJars();
        assertEquals(
                List.copyOf(declared).stream().sorted().toList(),
                staged.stream().sorted().toList(),
                "target/lib and the manifest disagree about what the agent needs at runtime");
    }

    /**
     * Argument parsing alone would pass on a jar that dies the moment the daemon starts, so this starts the
     * real loop against a port nothing listens on and waits for the agent's own words for "I could not get
     * through" — which is only reachable once the session, credential and JSON code have all loaded from
     * the classpath the artifact declares.
     */
    @Test
    void theDaemonLoopRunsFromTheShippedJarAlone() throws Exception {
        Path data = TARGET.resolve("agent-smoke-data");
        // A shipped agent now starts in enforce, so it needs a root before it will start at all - the same
        // thing an operator supplies on a first install.
        Path root = Files.createDirectories(TARGET.resolve("agent-smoke-root")).toAbsolutePath();
        List<String> arguments = List.of(
                AgentSettings.SERVER_OPTION + "=ws://127.0.0.1:1" + SessionPaths.AGENT_SESSION,
                AgentSettings.NAME_OPTION + "=artifact-smoke",
                "--data=" + data,
                "--code=not-a-real-code",
                AgentSettings.EXEC_ROOTS_OPTION + "=build=" + root);
        Process started = launch(arguments, "--data");
        try {
            String line = awaitLine(started, 45_000, new ArrayList<>());
            assertTrue(
                    line.contains(
                            "cannot reach the control plane at http://127.0.0.1:1" + SessionPaths.AGENT_ENROLLMENT),
                    "the agent has to name the endpoint it gave up on, not just that it failed: " + line);
            assertFalse(line.endsWith(": null"), "a null reason is the defect this line was written to avoid: " + line);
        } finally {
            started.destroyForcibly();
            started.waitFor(10, TimeUnit.SECONDS);
        }
    }

    /**
     * Launched with the inherited environment emptied of the agent's own knobs, so a {@code LIGHTNINGPOM_*}
     * variable left over in somebody's shell cannot answer the test on the artifact's behalf.
     */
    private static Process launch(List<String> arguments, String... alsoStrip) throws IOException {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-jar");
        command.add(agentJar().toString());
        command.addAll(arguments);

        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(key -> key.startsWith("LIGHTNINGPOM_"));
        for (String stripped : alsoStrip) {
            environment.remove(stripped.replace("--", "").replace("-", "_").toUpperCase());
        }
        return builder.start();
    }

    /**
     * Waits for the agent to name the endpoint it gave up on. A silent {@code null} says nothing about why the
     * daemon never got there, so whatever it did say travels with the failure.
     */
    private static String awaitLine(Process started, long timeoutMillis, List<String> seen) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (System.currentTimeMillis() < deadline && (line = reader.readLine()) != null) {
                seen.add(line);
                if (line.contains("cannot reach the control plane")) {
                    return line;
                }
            }
        }
        throw new AssertionError("the agent never reached its daemon loop; it said:\n" + String.join("\n", seen));
    }

    private static String drain(Process started) throws Exception {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line).append('\n');
            }
        }
        started.waitFor(30, TimeUnit.SECONDS);
        return text.toString();
    }

    private static List<String> manifestClassPath() throws IOException {
        try (JarFile jar = new JarFile(agentJar().toFile())) {
            Manifest manifest = jar.getManifest();
            assertNotNull(manifest, "the agent jar carries no manifest at all");
            String declared = manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
            assertNotNull(
                    declared,
                    "the manifest declares no Class-Path, so java -jar cannot resolve " + "anything the agent needs");
            return List.of(declared.split(" "));
        }
    }

    private static List<String> stagedJars() throws IOException {
        try (Stream<Path> files = Files.list(TARGET.resolve("lib"))) {
            return files.map(path -> "lib/" + path.getFileName().toString()).toList();
        }
    }

    private static Path agentJar() throws IOException {
        try (Stream<Path> jars = Files.list(TARGET)) {
            return jars.filter(path -> path.getFileName().toString().startsWith("next-agent-"))
                    .filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no built agent jar in target/ — this class only "
                            + "means something once the package phase has run"));
        }
    }
}
