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

import com.lightningpom.core.process.ProcessTermination;
import com.lightningpom.core.security.Digests;
import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandOutputStream;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Runs a dispatched command directly: {@code argv} is handed to the operating system as an argument
 * vector, never through a shell, so metacharacters such as {@code ;}, {@code $} or {@code *} stay
 * literal arguments.
 *
 * <p>Output is capped. The returned digest covers the retained prefix, and {@code stdoutBytes}
 * reports the full amount seen, so a caller can tell "short output" from "truncated output". The
 * digest is taken with {@link Digests}, the same SHA-256 every other stored digest in the platform uses.
 */
public final class CommandRunner {

    public static final int DEFAULT_MAX_OUTPUT_BYTES = 65_536;

    /**
     * How long both readers together may hold a run after its child is gone. The budget is for the pair,
     * not for each: the streams are read at the same time, so a run waiting out a pipe some orphan still
     * holds owes that wait once, whatever the number of streams.
     */
    private static final long READER_JOIN_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(5);

    private static final System.Logger LOG = System.getLogger(CommandRunner.class.getName());

    private final CommandRunPipes pipes;

    /**
     * What this machine is willing to run, and where. The policy is a collaborator rather than a branch inside
     * this class because the decision must be the same one for every path that spawns a process; a check that
     * lives in one caller is a check the next caller forgets.
     */
    private final ExecutionPolicy policy;

    /**
     * The children this runner is waiting on, by command id, so an abort arriving on the session thread can
     * reach the process the command thread owns. Without it the only way to stop a command was its own timeout.
     */
    private final Map<String, Process> live = new ConcurrentHashMap<>();

    /** Ids somebody asked to stop, so the waiting thread reports "stopped" rather than the signal's exit code. */
    private final Set<String> aborted = ConcurrentHashMap.newKeySet();

    public CommandRunner() {
        this(DEFAULT_MAX_OUTPUT_BYTES);
    }

    public CommandRunner(int maxOutputBytes) {
        this(
                maxOutputBytes,
                ExecutionPolicy.shadowing(
                        ExecRoots.disabled(),
                        ExecutionEnvironment.baseline(),
                        Clock.systemUTC().instant().plus(Duration.ofDays(30))));
    }

    public CommandRunner(int maxOutputBytes, ExecutionPolicy policy) {
        ExecUser.requireNonRoot();
        this.pipes = new CommandRunPipes(maxOutputBytes);
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    /**
     * Stops one running command. Returns whether there was anything to stop: an id that already finished is not
     * an error here, because its result frame is already on the way and the caller's own dispatch will return
     * it. Killing is the same forcible destroy the timeout path uses, so a child that ignores SIGTERM cannot
     * survive an abort either.
     */
    public boolean abort(String commandId) {
        Process process = live.get(commandId);
        if (process == null) {
            return false;
        }
        aborted.add(commandId);
        ProcessTermination.terminate(process, Duration.ofSeconds(2));
        return true;
    }

    /** The ACK-capable form: false means a descendant could not be confirmed gone. */
    public boolean abortConfirmed(String commandId) {
        Process process = live.get(commandId);
        if (process == null) {
            return true;
        }
        aborted.add(commandId);
        return ProcessTermination.terminate(process, Duration.ofSeconds(2));
    }

    /**
     * The same run with no subscriber to the live chunks: a caller that only wants the outcome gets it, while
     * the captured prefix and its digest are unchanged. Streaming is a notification, not part of the result.
     */
    public CommandResult run(com.lightningpom.protocol.CommandExecutionSpec spec) {
        return run(spec, output -> {});
    }

    /**
     * The one path: the working directory is a root id plus a relative path - or neither, for a definition that
     * has no directory - and the proof the policy produced is logged here because the wire result intentionally
     * carries only the command's outcome. A refusal is thrown before any process is created, so an untrusted
     * directory never spawns.
     */
    public CommandResult run(com.lightningpom.protocol.CommandExecutionSpec spec, Consumer<CommandOutput> output) {
        ExecutionPolicy.Decision decision = policy.decide(
                null, spec.rootId(), spec.relativePath(), spec.environment(), spec.pathPrepend(), spec.policyId());
        System.Logger.Level level = decision.wouldRefuse() ? System.Logger.Level.WARNING : System.Logger.Level.INFO;
        LOG.log(
                level,
                () -> "command " + spec.commandId() + " executed under policy " + decision.policyId() + " in root "
                        + decision.cwdRootId() + "/" + decision.cwdRelative() + " with environment "
                        + com.lightningpom.core.security.Digests.sha256Hex(
                                com.lightningpom.agent.exec.ExecutionEnvironment.digest(decision.environment()))
                        + (decision.wouldRefuse() ? " (would refuse: " + decision.refusalCode() + ")" : ""));
        return execute(spec.commandId(), spec.argv(), spec.timeoutMillis(), decision, output);
    }

    private CommandResult execute(
            String commandId,
            List<String> argv,
            long timeoutMillis,
            ExecutionPolicy.Decision decision,
            Consumer<CommandOutput> output) {
        if (decision.wouldRefuse()) {
            // In shadow mode the command still runs; the refusal is recorded so a deployment can see what
            // enforcing would change before it changes anything.
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the execution policy would refuse this command (" + decision.refusalCode() + " "
                            + decision.refusalField() + "): " + decision.refusalReason());
        }
        Process process;
        try {
            // The directory and the environment are the policy's, not this method's: ProcessLauncher is the
            // only place the agent builds a process, and the after-start check rides along with the start.
            process = ProcessLauncher.start(argv, decision, policy);
        } catch (IOException e) {
            throw new CommandExecutionException("cannot start " + argv.getFirst(), e);
        }

        live.put(commandId, process);
        try {
            return await(commandId, timeoutMillis, process, output, decision);
        } finally {
            // Both maps are cleaned on every exit, including the interrupt path: an entry that outlived its
            // process would let a later abort claim it killed something that is already gone.
            live.remove(commandId);
            aborted.remove(commandId);
        }
    }

    // PMD.CloseResource: close() waits for tasks that may be parked on a pipe a grandchild still holds;
    // the executor is shut down now and joined with a deadline instead, as explained below.
    @SuppressWarnings("PMD.CloseResource")
    private CommandResult await(
            String commandId,
            long timeoutMillis,
            Process process,
            Consumer<CommandOutput> output,
            ExecutionPolicy.Decision decision) {
        Captured stdout;
        Captured stderr;
        Integer exitCode = null;
        boolean timedOut = false;

        // Not try-with-resources on purpose. close() on an executor waits for its tasks to finish, and a
        // reader parked in pipes.read() on a pipe some grandchild still holds the write end of would turn that
        // wait into a hang that outlives the command, the timeout and the abort: the entry in live would
        // never be removed and the machine would keep being asked about a command that already ended.
        // The executor is shut down with a deadline instead, and a reader that ignores both the closed pipe
        // and the interrupt is abandoned rather than joined.
        ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor();
        try {
            // The readers publish every capture they hold, so a join that gives up waiting still reports
            // what the reader had seen rather than discarding it: the bytes are real, their end is not.
            AtomicReference<Captured> outLatest = new AtomicReference<>();
            AtomicReference<Captured> errLatest = new AtomicReference<>();
            // Set before the pipes are closed below: a read that returns because of our own teardown is
            // not the command's end of stream, and some platforms wake a blocked read on close while
            // others let it hang until the join deadline - on both, the flag is what tells the reader
            // that whatever ended its loop was us.
            AtomicBoolean tearingDown = new AtomicBoolean();
            AtomicLong outputSeq = new AtomicLong();
            Future<Captured> out = readers.submit(() -> pipes.read(
                    process.getInputStream(),
                    outLatest::set,
                    tearingDown,
                    output,
                    commandId,
                    outputSeq,
                    CommandOutputStream.STDOUT));
            Future<Captured> err = readers.submit(() -> pipes.read(
                    process.getErrorStream(),
                    errLatest::set,
                    tearingDown,
                    output,
                    commandId,
                    outputSeq,
                    CommandOutputStream.STDERR));

            boolean finished;
            try {
                finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                // Interrupted means we are shutting down. The child must die with us, otherwise the
                // signal is swallowed and a command keeps running on a machine nobody is watching.
                Thread.currentThread().interrupt();
                pipes.kill(process);
                throw new CommandExecutionException("interrupted while waiting for " + commandId, e);
            }

            if (aborted.contains(commandId)) {
                // No exit code: the command was stopped, it did not finish. Reporting the destroy signal's
                // code would read as "the program exited with 137", which is a different fact.
                exitCode = null;
            } else if (finished) {
                exitCode = process.exitValue();
            } else {
                pipes.kill(process);
                timedOut = true;
            }

            // The child is gone or destroyed here, but its pipes may not be: a grandchild that inherited
            // stdout keeps the write end open, so the readers would otherwise wait for an EOF nobody is
            // left to send. Closing our ends releases them where the platform wakes a blocked read on
            // close, and costs nothing where it does not, because the joins below are bounded either way.
            tearingDown.set(true);
            pipes.closePipes(process);

            // One budget for both readers, not one per reader. Two sequential five-second joins spent ten
            // seconds of wall clock on a run whose own timeout had been three hundred milliseconds, so a
            // command that timed out came back after twelve and the run reported "the runner waited out
            // the child" for a child it had killed on time. The readers already run concurrently; the wall
            // clock only ever needed to be the longer of the two waits, never their sum.
            long joinDeadline = System.nanoTime() + READER_JOIN_BUDGET_NANOS;
            stdout = pipes.join(out, outLatest, joinDeadline);
            stderr = pipes.join(err, errLatest, joinDeadline);
        } finally {
            readers.shutdownNow();
            pipes.awaitReaders(readers);
        }

        return new CommandResult(
                commandId,
                exitCode,
                stdout.digest(),
                pipes.sized(stdout.totalBytes()),
                stderr.digest(),
                pipes.sized(stderr.totalBytes()),
                stdout.truncated() || stderr.truncated(),
                timedOut,
                stdout.incomplete() || stderr.incomplete(),
                List.of(),
                false,
                false,
                decision.policyId(),
                decision.cwdRootId(),
                decision.cwdRelative(),
                decision.environment().keySet().stream().sorted().toList(),
                ExecutionEnvironment.digest(decision.environment()),
                decision.refusalCode(),
                decision.refusalField());
    }

    record Captured(OpaqueBytes digest, long totalBytes, boolean truncated, boolean incomplete) {
        static final Captured EMPTY = new Captured(CommandResult.EMPTY_SHA256, 0L, false, false);

        /** The reader never answered; the capture is a placeholder, not a fact about the command. */
        static final Captured UNSEEN = new Captured(CommandResult.EMPTY_SHA256, 0L, false, true);
    }
}
