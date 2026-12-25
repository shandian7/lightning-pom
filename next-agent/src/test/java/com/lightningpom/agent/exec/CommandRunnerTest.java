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
package com.lightningpom.agent.exec;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandRunnerTest {

    private static String javaBinary;

    @BeforeAll
    static void locateJvm() {
        javaBinary = ProcessHandle.current().info().command().orElse(null);
        Assumptions.assumeTrue(javaBinary != null, "cannot resolve the running JVM image path");
    }

    /** The one dispatch shape: a root id the agent resolves, or none for a definition that has no directory. */
    private static CommandExecutionSpec spec(
            String commandId, List<String> argv, String rootId, long timeoutMillis, Map<String, String> environment) {
        return new CommandExecutionSpec(commandId, argv, rootId, null, timeoutMillis, environment, List.of(), null);
    }

    @Test
    void argumentsReachTheProcessExactlyAsSent(@TempDir Path dir) throws IOException {
        Path dump = dir.resolve("argv-dump.txt");
        List<String> argv = List.of(
                javaBinary,
                "-cp",
                System.getProperty("java.class.path"),
                ProbeProcesses.class.getName(),
                "dump",
                dump.toString(),
                "a;b",
                "$(whoami)",
                "hello world",
                "--flag=|pipe",
                "C:\\Users\\me",
                "`id`",
                "&&echo",
                "%PATH%");

        CommandResult result = new CommandRunner(4096).run(spec("c1", argv, null, 60_000, Map.of()));

        assertEquals(0, result.exitCode(), "child should exit cleanly");
        assertFalse(result.timedOut());
        assertEquals(CommandResult.EMPTY_SHA256, result.stdoutSha256(), "dump mode writes nothing to stdout");

        List<String> lines = Files.readAllLines(dump, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank())
                .toList();
        assertEquals(
                List.of(
                        "ARG=[a;b]",
                        "ARG=[$(whoami)]",
                        "ARG=[hello world]",
                        "ARG=[--flag=|pipe]",
                        "ARG=[C:\\Users\\me]",
                        "ARG=[`id`]",
                        "ARG=[&&echo]",
                        "ARG=[%PATH%]"),
                lines,
                "argv must not be reinterpreted by a shell");
    }

    /**
     * A root this machine never declared is refused before any process is created, and the same command under a
     * declared root runs. The refusal is the point - the machine decides what may run here, not the peer, and the
     * peer cannot widen that decision by naming a directory instead of a root.
     */
    @Test
    void aRootThisMachineNeverDeclaredIsRefusedAndADeclaredOneRuns(@TempDir Path dir) throws IOException {
        Path root = Files.createDirectories(dir.resolve("work"));
        ExecutionPolicy policy = ExecutionPolicy.enforcing(
                ExecRoots.parse("build=" + root.toAbsolutePath()), ExecutionEnvironment.baseline());
        CommandRunner runner = new CommandRunner(4096, policy);
        List<String> argv =
                List.of(javaBinary, "-cp", System.getProperty("java.class.path"), ProbeProcesses.class.getName());

        assertThrows(
                CommandRefusedException.class,
                () -> runner.run(spec("unknown-root", argv, "other", 60_000, Map.of())),
                "a root id outside this machine's own configuration is refused before any process is created");

        CommandResult inside = runner.run(spec("declared-root", argv, "build", 60_000, Map.of()));
        assertEquals(0, inside.exitCode(), "the same command runs under a root this machine declared");
    }

    /**
     * A bare {@code *} is not shell-expanded here, but it does not arrive intact on Windows either:
     * the C runtime that starts an msvcrt-linked child (which {@code java.exe} is) expands
     * {@code *} and {@code ?} against the working directory before that child sees them. A
     * {@code .bat} or {@code .cmd} target cannot be spawned directly at all. The agent's command
     * allowlist has to treat these two shapes as unsafe inputs rather than assume ProcessBuilder is
     * the last word.
     */
    @Test
    void bareWildcardsAreExpandedByTheWindowsRuntime(@TempDir Path dir) throws IOException {
        Assumptions.assumeTrue(
                System.getProperty("os.name").toLowerCase().contains("windows"),
                "C runtime globbing is a Windows behaviour");

        Files.writeString(dir.resolve("alpha.txt"), "a");
        Files.writeString(dir.resolve("beta.txt"), "b");
        Path dump = dir.resolve("wildcard.txt");

        CommandResult result = new CommandRunner(4096)
                .run(spec(
                        "c2",
                        List.of(
                                javaBinary,
                                "-cp",
                                System.getProperty("java.class.path"),
                                ProbeProcesses.class.getName(),
                                "dump",
                                dump.toString(),
                                "*"),
                        null,
                        60_000,
                        Map.of()));

        assertEquals(0, result.exitCode());
        List<String> lines = Files.readAllLines(dump, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank())
                .toList();

        assertEquals(
                List.of("ARG=[alpha.txt]", "ARG=[beta.txt]"),
                lines.stream().sorted().toList(),
                "one bare * argument arrived as two, so the C runtime expanded it before the child ran");
    }

    @Test
    void aCommandOverItsTimeoutIsKilledNotWaitedOut() {
        CommandExecutionSpec spec = spec(
                "slow",
                List.of(
                        javaBinary,
                        "-cp",
                        System.getProperty("java.class.path"),
                        ProbeProcesses.class.getName(),
                        "sleep",
                        "60000"),
                null,
                300,
                Map.of());

        long started = System.nanoTime();
        CommandResult result = new CommandRunner(1024).run(spec);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertTrue(result.timedOut());
        assertNull(result.exitCode(), "a killed process has no exit code to report");
        assertTrue(elapsedMillis < 10_000, "the runner waited out the child instead of killing it: " + elapsedMillis);
    }

    @Test
    void outputPastTheCapIsTruncatedAndTheDigestCoversTheKeptPrefix() {
        int cap = 1_024;
        CommandExecutionSpec spec = spec(
                "spam",
                List.of(
                        javaBinary,
                        "-cp",
                        System.getProperty("java.class.path"),
                        ProbeProcesses.class.getName(),
                        "spam",
                        "8000"),
                null,
                30_000,
                Map.of());

        CommandResult result = new CommandRunner(cap).run(spec);

        assertEquals(0, result.exitCode());
        assertTrue(result.truncated());
        assertEquals(8_000, result.stdoutBytes(), "the full byte count is reported, not the kept prefix");
        assertEquals(sha256OfXBytes(cap), result.stdoutSha256());
    }

    /**
     * An abort has to reach the process another thread owns, and the answer must not look like an exit code:
     * a killed child reports the destroy signal's status, and calling that "the program exited with 137" would
     * be a different fact from "we stopped it".
     */
    @Test
    void anAbortKillsTheChildAndReportsNoExitCode() throws Exception {
        CommandRunner runner = new CommandRunner();
        List<String> argv = List.of(
                javaBinary,
                "-cp",
                System.getProperty("java.class.path"),
                ProbeProcesses.class.getName(),
                "sleep",
                "60000");
        CommandExecutionSpec spec = spec("abort-me", argv, null, 120_000, Map.of());
        CompletableFuture<CommandResult> running = CompletableFuture.supplyAsync(() -> runner.run(spec));

        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(20))
                .alias("the child becomes abortable once the registry is filled")
                .until(() -> runner.abort("abort-me"));

        CommandResult result = running.get(30, TimeUnit.SECONDS);
        assertNull(result.exitCode(), "an aborted command reports the kill signal's status as if the program exited");
        assertFalse(result.timedOut(), "an abort is not a timeout: somebody asked for it");
    }

    @Test
    void abortingAnIdThatIsNotRunningSaysSoInsteadOfClaimingAKill() {
        assertFalse(
                new CommandRunner().abort("never-dispatched"),
                "an abort of an unknown id reported success, which is how a no-op reads as a stopped process");
    }

    /**
     * The regression this command exists for: a script that spawns a child and exits, with the child
     * inheriting stdout. The direct child is gone, so the command has finished, but the pipe's write end
     * is still held, and a runner that joined its reader threads - or closed its executor with
     * try-with-resources - would wait forever for an EOF nobody is left to send. The run must come back
     * on time even though a process nobody named is still holding the pipe.
     */
    @Test
    void aGrandchildHoldingStdoutCannotOutliveTheTimeoutOfTheRunItself(@TempDir Path dir) throws Exception {
        Path holderPid = dir.resolve("holder.pid");
        CommandExecutionSpec spec = spec(
                "leaky",
                List.of(
                        javaBinary,
                        "-cp",
                        System.getProperty("java.class.path"),
                        ProbeProcesses.class.getName(),
                        "leave-holder",
                        "60000",
                        holderPid.toString()),
                null,
                5_000,
                Map.of());

        long started = System.nanoTime();
        CommandResult result = new CommandRunner(1024).run(spec);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertEquals(0, result.exitCode(), "the direct child exits cleanly; only its orphan holds the pipe");
        assertFalse(result.timedOut());
        assertTrue(
                elapsedMillis < 10_000,
                "the run waited on a pipe held by a process it did not start: " + elapsedMillis + " ms");
        // The honesty half of the regression: the command wrote four bytes before planting the holder,
        // the reader captured them but never saw an EOF inside the join deadline. The old shape reported
        // this as empty output - a digest of nothing, zero bytes, truncated=false - indistinguishable
        // from a command that printed nothing. What reaches the caller now says so.
        assertEquals(4, result.stdoutBytes(), "the bytes the command did write are counted, not erased");
        assertTrue(result.outputIncomplete(), "the missing EOF is reported, not swallowed into empty output");
        assertFalse(result.truncated(), "an unknown end is not the cap's truncation; the two stay apart");

        killWhoeverHolds(holderPid);
    }

    /**
     * The other half of the same regression: a command still running with a child of its own must take
     * the whole tree with it when its timeout fires, or the machine keeps running processes nobody is
     * waiting for and the abort path can never reach them again.
     */
    @Test
    void aTimeoutKillsTheChildrenTheCommandSpawned(@TempDir Path dir) throws Exception {
        Path holderPid = dir.resolve("holder.pid");
        List<String> argv = List.of(
                javaBinary,
                "-cp",
                System.getProperty("java.class.path"),
                ProbeProcesses.class.getName(),
                "spawn-and-sleep",
                "60000",
                holderPid.toString());
        CommandExecutionSpec spec = spec("tree", argv, null, 300, Map.of());

        long started = System.nanoTime();
        CommandResult result = new CommandRunner(1024).run(spec);
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;

        assertTrue(result.timedOut());
        assertNull(result.exitCode());
        assertTrue(elapsedMillis < 10_000, "the runner waited out the tree instead of killing it: " + elapsedMillis);

        long pid = Long.parseLong(waitForPidFile(holderPid).trim());
        assertFalse(stillRunning(pid), "the command's child survived the timeout that killed the command itself");
    }

    /**
     * Whether the pid is still running, which is not the same question as {@link ProcessHandle#isAlive()} once
     * the process has been killed and nobody is left to reap it. A killed holder in a container is exactly
     * that: its parent was killed with it, the container's PID 1 is a shell that never calls {@code wait()},
     * so the entry stays in the table as a zombie and {@code isAlive()} answers true for a process that holds
     * no memory, no file descriptor and no pipe. That is a fact about the container's init, not about the
     * runner, so the answer is read from the state the kernel keeps; everywhere else a reaping parent leaves
     * nothing behind to misread and the handle's own answer is the whole answer.
     */
    private static boolean stillRunning(long pid) {
        ProcessHandle handle = ProcessHandle.of(pid).orElse(null);
        if (handle == null || !handle.isAlive()) {
            return false;
        }
        try {
            // /proc/<pid>/stat is "pid (comm) state ..." and comm may itself contain spaces or brackets, so
            // the state is the field after the last closing bracket.
            String stat = Files.readString(Path.of("/proc", Long.toString(pid), "stat"));
            char state = stat.charAt(stat.lastIndexOf(')') + 2);
            return state != 'Z' && state != 'X' && state != 'x';
        } catch (IOException | RuntimeException noProcfs) {
            return true;
        }
    }

    /** The holder writes its pid once it has started; until then the tree has not been planted yet. */
    private static String waitForPidFile(Path holderPid) throws Exception {
        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(20))
                .alias("the holder writes " + holderPid)
                .until(() -> Files.exists(holderPid));
        return Files.readString(holderPid);
    }

    /** Cleanup for the orphan the leave-holder mode plants: nothing the runner can reach, only the test. */
    private static void killWhoeverHolds(Path holderPid) {
        try {
            long pid = Long.parseLong(Files.readString(holderPid).trim());
            ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
        } catch (IOException | RuntimeException e) {
            // the holder never started, or already died; either way nothing is left to clean
        }
    }

    @Test
    void anUnknownModeFailsTheChildInsteadOfPretendingSuccess(@TempDir Path dir) {
        Path dump = dir.resolve("never-written.txt");
        List<String> argv = List.of(
                javaBinary,
                "-cp",
                System.getProperty("java.class.path"),
                ProbeProcesses.class.getName(),
                "no-such-mode",
                dump.toString());

        CommandResult result = new CommandRunner(4096).run(spec("c-mode", argv, null, 60_000, Map.of()));

        assertTrue(
                result.exitCode() == null || result.exitCode() != 0,
                "a child that does not know its mode must not exit cleanly");
        assertFalse(result.timedOut(), "the failure is instant, not a hang the timeout rescued");
        assertTrue(Files.notExists(dump), "no output file is written for a mode the child refuses");
    }

    @Test
    void aMissingExecutableIsReportedNotSwallowed() {
        CommandExecutionSpec spec = spec("bad", List.of("lightningpom-does-not-exist"), null, 5_000, Map.of());

        assertThrows(CommandExecutionException.class, () -> new CommandRunner(1024).run(spec));
    }

    @Test
    void collectedOutputIsOrderedAcrossBothPipesAndKeepsUtf8Intact() {
        List<com.lightningpom.protocol.CommandOutput> outputs = Collections.synchronizedList(new ArrayList<>());
        CommandExecutionSpec spec = spec(
                "output",
                List.of(
                        javaBinary,
                        "-cp",
                        System.getProperty("java.class.path"),
                        ProbeProcesses.class.getName(),
                        "output"),
                null,
                30_000,
                Map.of());

        CommandResult result = new CommandRunner(4096).run(spec, outputs::add);

        assertEquals(0, result.exitCode());
        assertEquals(2, outputs.size());
        assertEquals(
                List.of(1L, 2L),
                outputs.stream()
                        .map(com.lightningpom.protocol.CommandOutput::seq)
                        .sorted()
                        .toList());
        assertTrue(outputs.stream().anyMatch(output -> output.text().equals("out-你好")));
        assertTrue(outputs.stream().anyMatch(output -> output.text().equals("err-✓")));
    }

    @Test
    void environmentReachesTheChild(@TempDir Path dir) throws IOException {
        Path out = dir.resolve("env.txt");
        List<String> argv = List.of(
                javaBinary,
                "-cp",
                System.getProperty("java.class.path"),
                ProbeProcesses.class.getName(),
                "env",
                out.toString(),
                "LP_PROBE");

        CommandResult result =
                new CommandRunner(4096).run(spec("env", argv, null, 30_000, Map.of("LP_PROBE", "sentinel-value")));

        assertEquals(0, result.exitCode());
        assertEquals("sentinel-value", Files.readString(out, StandardCharsets.UTF_8));
    }

    private static OpaqueBytes sha256OfXBytes(int count) {
        byte[] prefix = new byte[count];
        Arrays.fill(prefix, (byte) 'x');
        try {
            return OpaqueBytes.of(MessageDigest.getInstance("SHA-256").digest(prefix));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
