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

import static com.lightningpom.core.port.BuildDaemon.Output;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.protocol.BuildLogStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The process plumbing every build step shares: the quoting that keeps a path one shell word, the cancel
 * that stops a build, the pump that streams a child's output, and the sweep that ends a child with its
 * whole tree.
 */
class BuildProcessesTest {

    @Test
    void aPathIsOneShellWord() {
        assertEquals(
                "'/tmp/a b'",
                BuildProcesses.shellQuote(Path.of("/tmp/a b")),
                "a space must not split the word into two arguments");
        assertEquals(
                "'/tmp/it'\\''s'",
                BuildProcesses.shellQuote(Path.of("/tmp/it's")),
                "an embedded quote must not end the word early");
    }

    @Test
    void aCancelledBuildFailsWithTheCancelledCode() {
        BuildFailedException refused =
                assertThrows(BuildFailedException.class, () -> BuildProcesses.checkCancelled(() -> true));
        assertEquals("CANCELLED", refused.reason(), "the reason is the platform code the end frame carries");
        BuildProcesses.checkCancelled(() -> false);
    }

    @Test
    void theOutputPumpStreamsWhatTheChildWrote() throws Exception {
        List<String> lines = new ArrayList<>();
        Output output = (stream, text) -> lines.add(stream + ":" + text);

        Thread drain = BuildProcesses.pump(
                new ByteArrayInputStream("hello\n".getBytes(StandardCharsets.UTF_8)), BuildLogStream.STDOUT, output);
        BuildProcesses.awaitDrain(drain);

        assertEquals(List.of("STDOUT:hello\n"), lines, "the child's own output reaches the build log");
    }

    @Test
    void killingAChildTakesItsDescendantsWithIt() throws Exception {
        Process child = startSleeper();
        long descendant = readPid(child);
        assertTrue(alive(descendant), "the descendant is running before the sweep");

        BuildProcesses.killTree(child);

        assertTrue(child.waitFor(10, TimeUnit.SECONDS), "the child is gone after the sweep");
        assertFalse(
                alive(descendant),
                "the descendant goes with it: a build that leaves children behind keeps"
                        + " holding whatever it was serving");
        BuildProcesses.closePipes(child);
    }

    /** Starts the helper that reports a descendant's pid. */
    private static Process startSleeper() throws Exception {
        String java = ProcessHandle.current().info().command().orElseThrow();
        // The child's own stderr stays out of the pipe the pid is read from: a JVM that prints a
        // notice about its options must not push the pid off the first line.
        return new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), Sleeper.class.getName()).start();
    }

    /** The first line the helper prints: the pid of the descendant it started. */
    private static long readPid(Process child) throws Exception {
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8));
        String line = reader.readLine();
        assertTrue(line != null && line.matches("[0-9]+"), "the helper reported a pid, got: " + line);
        return Long.parseLong(line);
    }

    /** Whether a pid is still running; a process that died but was not reaped yet counts as gone. */
    private static boolean alive(long pid) throws InterruptedException {
        for (int attempt = 0; attempt < 20; attempt++) {
            Optional<ProcessHandle> handle = ProcessHandle.of(pid);
            if (handle.isEmpty() || !handle.get().isAlive()) {
                return false;
            }
            Thread.sleep(100);
        }
        return true;
    }
}
