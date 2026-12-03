package com.lightningpom.agent.exec;

import com.lightningpom.core.process.ProcessTermination;
import com.lightningpom.core.security.Digests;
import com.lightningpom.protocol.CommandDispatch;
import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandOutputStream;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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

    private final int maxOutputBytes;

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
                        java.time.Clock.systemUTC().instant().plus(java.time.Duration.ofDays(30))));
    }

    public CommandRunner(int maxOutputBytes, ExecutionPolicy policy) {
        ExecUser.requireNonRoot();
        this.maxOutputBytes = maxOutputBytes;
        this.policy = java.util.Objects.requireNonNull(policy, "policy");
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
        return ProcessTermination.terminate(process, java.time.Duration.ofSeconds(2));
    }

    public CommandResult run(CommandDispatch dispatch) {
        return run(dispatch, output -> {});
    }

    public CommandResult run(CommandDispatch dispatch, Consumer<CommandOutput> output) {
        return execute(
                dispatch.commandId(),
                dispatch.argv(),
                dispatch.timeoutMillis(),
                policy.decide(dispatch.workingDirectory(), dispatch.environment()),
                output);
    }

    /**
     * The V2 path: the working directory is a root id plus a relative path, and the proof the policy produced
     * is logged here because the wire result intentionally carries only the command's outcome. The refusal is
     * thrown before any process is created, same as the legacy path, so an untrusted directory never spawns.
     */
    public CommandResult run(com.lightningpom.protocol.CommandExecutionSpec spec, Consumer<CommandOutput> output) {
        ExecutionPolicy.Decision decision = policy.decide(
                null, spec.rootId(), spec.relativePath(), spec.environment(), spec.pathPrepend(), spec.policyId());
        java.lang.System.Logger.Level level =
                decision.wouldRefuse() ? java.lang.System.Logger.Level.WARNING : java.lang.System.Logger.Level.INFO;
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
            java.util.List<String> argv,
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
            throw new CommandExecutionException("cannot start " + argv.get(0), e);
        }

        live.put(commandId, process);
        try {
            return await(commandId, argv, timeoutMillis, process, output, decision);
        } finally {
            // Both maps are cleaned on every exit, including the interrupt path: an entry that outlived its
            // process would let a later abort claim it killed something that is already gone.
            live.remove(commandId);
            aborted.remove(commandId);
        }
    }

    private CommandResult await(
            String commandId,
            java.util.List<String> argv,
            long timeoutMillis,
            Process process,
            Consumer<CommandOutput> output,
            ExecutionPolicy.Decision decision) {
        Captured stdout;
        Captured stderr;
        Integer exitCode = null;
        boolean timedOut = false;

        // Not try-with-resources on purpose. close() on an executor waits for its tasks to finish, and a
        // reader parked in read() on a pipe some grandchild still holds the write end of would turn that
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
            Future<Captured> out = readers.submit(() -> read(
                    process.getInputStream(),
                    outLatest::set,
                    tearingDown,
                    output,
                    commandId,
                    outputSeq,
                    CommandOutputStream.STDOUT));
            Future<Captured> err = readers.submit(() -> read(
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
                kill(process);
                throw new CommandExecutionException("interrupted while waiting for " + commandId, e);
            }

            if (aborted.contains(commandId)) {
                // No exit code: the command was stopped, it did not finish. Reporting the destroy signal's
                // code would read as "the program exited with 137", which is a different fact.
                exitCode = null;
            } else if (finished) {
                exitCode = process.exitValue();
            } else {
                kill(process);
                timedOut = true;
            }

            // The child is gone or destroyed here, but its pipes may not be: a grandchild that inherited
            // stdout keeps the write end open, so the readers would otherwise wait for an EOF nobody is
            // left to send. Closing our ends releases them where the platform wakes a blocked read on
            // close, and costs nothing where it does not, because the joins below are bounded either way.
            tearingDown.set(true);
            closePipes(process);

            // One budget for both readers, not one per reader. Two sequential five-second joins spent ten
            // seconds of wall clock on a run whose own timeout had been three hundred milliseconds, so a
            // command that timed out came back after twelve and the run reported "the runner waited out
            // the child" for a child it had killed on time. The readers already run concurrently; the wall
            // clock only ever needed to be the longer of the two waits, never their sum.
            long joinDeadline = System.nanoTime() + READER_JOIN_BUDGET_NANOS;
            stdout = join(out, outLatest, joinDeadline);
            stderr = join(err, errLatest, joinDeadline);
        } finally {
            readers.shutdownNow();
            awaitReaders(readers);
        }

        return new CommandResult(
                commandId,
                exitCode,
                stdout.digest(),
                sized(stdout.totalBytes()),
                stderr.digest(),
                sized(stderr.totalBytes()),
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

    private static void kill(Process process) {
        // A command may spawn children, and a service-style script leaves them behind: killing only the
        // direct child would strand them on the customer's machine, still running and still holding the
        // pipes this runner is about to close. The descendants are collected and destroyed before the
        // child itself, and swept again after the destroy - a second generation forked between the first
        // collection and the death would otherwise be adopted by init and survive it.
        //
        // That second sweep is a best effort, not a guarantee: a grandchild forked after it is adopted by
        // init and outlives everything here. The complete answer is a process group the child owns -
        // start under setsid on POSIX, kill the negative pgid, a Job Object on Windows - with the
        // descendant walk as the fallback; this shape keeps the sweep without asking the deployment for
        // anything the JVM cannot do by itself.
        List<ProcessHandle> first = process.toHandle().descendants().toList();
        for (ProcessHandle descendant : first) {
            descendant.destroyForcibly();
        }
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (ProcessHandle descendant : process.toHandle().descendants().toList()) {
            if (!first.contains(descendant)) {
                descendant.destroyForcibly();
            }
        }
    }

    private static void closePipes(Process process) {
        try {
            process.getInputStream().close();
        } catch (IOException e) {
            // already closed by the kill, or nothing was ever written to answer for
        }
        try {
            process.getErrorStream().close();
        } catch (IOException e) {
            // same
        }
        try {
            process.getOutputStream().close();
        } catch (IOException e) {
            // same
        }
    }

    private static void awaitReaders(ExecutorService readers) {
        try {
            readers.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int sized(long bytes) {
        return bytes > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) bytes;
    }

    /**
     * The reader's answer, or the honest admission that it never answered. Every failure path here used to
     * say "empty output" - a zero-byte capture with a real digest of nothing - which reads exactly like a
     * command that printed nothing and is a lie the operator cannot see through. Whatever this method
     * returns, {@code incomplete} is the caller's instruction to say "the end never arrived".
     */
    private static Captured join(Future<Captured> future, AtomicReference<Captured> latest, long deadlineNanos) {
        // A reader that already answered still answers when the budget is spent: get(0) returns a
        // completed future's value instead of throwing, so only a reader that is genuinely still blocked
        // on the pipe is reported as incomplete.
        long remaining = Math.max(0L, deadlineNanos - System.nanoTime());
        try {
            return future.get(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unseenOr(latest);
        } catch (ExecutionException | TimeoutException e) {
            return unseenOr(latest);
        }
    }

    /**
     * The join gave up; what the reader had already captured is reported rather than discarded, marked
     * incomplete because its end never arrived. {@code UNSEEN} stands in only when the reader had read
     * nothing at all - an empty capture that says so.
     */
    private static Captured unseenOr(AtomicReference<Captured> latest) {
        Captured seen = latest.get();
        if (seen == null) {
            return Captured.UNSEEN;
        }
        return new Captured(seen.digest(), seen.totalBytes(), seen.truncated(), true);
    }

    private Captured read(
            InputStream stream,
            Consumer<Captured> progress,
            AtomicBoolean tearingDown,
            Consumer<CommandOutput> output,
            String commandId,
            AtomicLong outputSeq,
            CommandOutputStream outputStream) {
        MessageDigest digest = Digests.newSha256();
        var decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        byte[] buffer = new byte[8_192];
        CharBuffer chars = CharBuffer.allocate(CommandOutput.MAX_TEXT_CHARS * 4);
        long total = 0L;
        long retained = 0L;
        try {
            int read;
            while ((read = stream.read(buffer)) >= 0) {
                total += read;
                if (retained < maxOutputBytes) {
                    int keep = Math.min(read, maxOutputBytes - (int) retained);
                    digest.update(buffer, 0, keep);
                    retained += keep;
                }
                decoder.decode(ByteBuffer.wrap(buffer, 0, read), chars, false);
                chars.flip();
                emit(output, commandId, outputSeq, outputStream, chars);
                chars.clear();
                // Published as it grows, so a join that gives up waiting still reports what was seen.
                // The snapshot is cloned rather than digesting the retained bytes again: memory stays
                // O(1) no matter how much a command prints, and the progress digest still covers
                // exactly the prefix the final result will name.
                progress.accept(capture(digest, total, false));
            }
            decoder.decode(ByteBuffer.allocate(0), chars, true);
            chars.flip();
            emit(output, commandId, outputSeq, outputStream, chars);
        } catch (IOException e) {
            // The stream was ended from outside us - the process died, or this runner closed the pipe
            // after the command had already exited. Whatever was captured stays valid, but the EOF was
            // not the command's own, so its completeness is the caller's to be told about, not assumed.
            return capture(digest, total, true);
        }
        // The loop ended the way a stream ends - but whose end was it? A natural EOF is the command's
        // own; a wake that our teardown's close caused answers with a -1 that looks identical on the
        // platforms where close wakes a reader. Only the command's own end vouches for completeness.
        return capture(digest, total, tearingDown.get());
    }

    private static void emit(
            Consumer<CommandOutput> output,
            String commandId,
            AtomicLong outputSeq,
            CommandOutputStream stream,
            CharBuffer chars) {
        if (!chars.hasRemaining()) {
            return;
        }
        output.accept(new CommandOutput(commandId, outputSeq.incrementAndGet(), stream, chars.toString(), false));
    }

    /**
     * What the digest holds after the bytes seen so far. The digest itself is cloned for the snapshot,
     * so the caller's copy is independent and the running digest keeps feeding; {@code digest()} on the
     * clone resets only the clone.
     */
    private Captured capture(MessageDigest digest, long totalBytes, boolean incomplete) {
        MessageDigest snapshot;
        try {
            snapshot = (MessageDigest) digest.clone();
        } catch (CloneNotSupportedException e) {
            // Every JDK provider supports clone(); if one does not, the honest answer is to fail the
            // reader rather than report a digest that covers nothing.
            throw new IllegalStateException("the SHA-256 provider does not support clone()", e);
        }
        return new Captured(OpaqueBytes.of(snapshot.digest()), totalBytes, totalBytes > maxOutputBytes, incomplete);
    }

    /**
     * What one reader made of one stream. {@code truncated} is the cap's own fact; {@code incomplete} is
     * the join's - the stream never showed an EOF inside the deadline, so even the bytes that did land
     * cannot be vouched for as the whole of what the command wrote.
     */
    private record Captured(OpaqueBytes digest, long totalBytes, boolean truncated, boolean incomplete) {
        private static final Captured EMPTY = new Captured(CommandResult.EMPTY_SHA256, 0L, false, false);

        /** The reader never answered; the capture is a placeholder, not a fact about the command. */
        private static final Captured UNSEEN = new Captured(CommandResult.EMPTY_SHA256, 0L, false, true);
    }
}
