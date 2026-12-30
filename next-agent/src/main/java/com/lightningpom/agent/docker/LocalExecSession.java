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
package com.lightningpom.agent.docker;

import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerDaemon.ExecOutput;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.DockerExecExit;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * One exec process as the engine sees it: an attach stream, a stdin pipe, and an exit code read after the
 * stream ends.
 *
 * <p>The command is already an argv list by the time it gets here. The stdin pipe is what turns
 * {@link #input(String)} into bytes the engine can forward without this class ever holding the caller's
 * thread: a write that blocks because the process is not reading parks the worker's own virtual thread,
 * not the session reader.
 *
 * <p>Cancellation closes the attach stream, which is the engine API's only way to stop an exec: there is no
 * kill endpoint for an exec id. That is why the contract calls it best effort - the process may outlive
 * the attach on the engine's side if it never writes again, and no client can do better through this API.
 */
final class LocalExecSession implements DockerDaemon.ExecSession {

    /**
     * How often an exec session asks whether the control plane has cancelled it. Short enough that closing a
     * terminal stops the process promptly, long enough that the check itself is not a cost.
     */
    private static final long EXEC_CANCEL_POLL_MILLIS = 100;

    /**
     * After an attach stream ends, the engine may need a tick to mark the exec as finished. The exit code is
     * read until it appears; this ceiling is what stops a broken engine from parking the session forever.
     */
    private static final long EXEC_INSPECT_TIMEOUT_MILLIS = 2_000;

    private static final long EXEC_INSPECT_POLL_MILLIS = 10;

    /** Enough typed input to bridge a slow process without turning stdin into another unbounded buffer. */
    private static final int EXEC_STDIN_BUFFER_BYTES = 64 * 1024;

    private final DockerClientPool clients;
    private final String execId;
    private final Consumer<ExecOutput> output;
    private final IntConsumer exit;
    private final BooleanSupplier controlPlaneCancelled;
    private final PipedInputStream stdinIn;
    private final PipedOutputStream stdinOut;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean stdinClosed = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean exitReported = new AtomicBoolean();
    private volatile ExecCallback callback;
    private volatile Thread watcher;

    LocalExecSession(
            DockerClientPool clients,
            String containerId,
            String execId,
            Consumer<ExecOutput> output,
            IntConsumer exit,
            BooleanSupplier controlPlaneCancelled) {
        this.clients = clients;
        this.execId = Objects.requireNonNull(execId, "execId");
        this.output = Objects.requireNonNull(output, "output");
        this.exit = Objects.requireNonNull(exit, "exit");
        this.controlPlaneCancelled = Objects.requireNonNull(controlPlaneCancelled, "cancelled");
        try {
            this.stdinIn = new PipedInputStream(EXEC_STDIN_BUFFER_BYTES);
            this.stdinOut = new PipedOutputStream(stdinIn);
        } catch (IOException e) {
            throw new DockerUnavailableException(
                    "the local docker engine could not attach stdin to the exec in " + containerId, e);
        }
    }

    @Override
    public void start() {
        if (!started.compareAndSet(false, true)) {
            throw new IllegalStateException("an exec session starts once");
        }
        if (isCancelled()) {
            // The cancel arrived while the engine was creating the exec. There is no stream to attach, and
            // the caller still deserves the one frame that ends the conversation.
            closeInput();
            reportExit(DockerExecExit.UNKNOWN_EXIT_CODE);
            return;
        }
        ExecCallback callback = new ExecCallback(output);
        this.callback = callback;
        Thread watcher = Thread.ofVirtual().name("docker-exec-cancel-", 0).start(this::watchForCancel);
        this.watcher = watcher;
        try {
            clients.exec()
                    .execStartCmd(execId)
                    .withDetach(false)
                    .withTty(false)
                    .withStdIn(stdinIn)
                    .exec(callback);
            callback.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DockerUnavailableException("the container exec was interrupted", e);
        } finally {
            watcher.interrupt();
            callback.close();
            closeInput();
        }
        // A failure caused by our own cancel is the close we just performed, not an engine fault.
        if (callback.failure() != null && !isCancelled()) {
            throw new DockerUnavailableException("the container exec failed", callback.failure());
        }
        reportExit(inspectExit(isCancelled() ? DockerExecExit.UNKNOWN_EXIT_CODE : null));
    }

    @Override
    public void input(String text) {
        Objects.requireNonNull(text, "text");
        if (isCancelled() || stdinClosed.get()) {
            // A terminal that was closed while a keystroke was in flight: drop the keystroke rather than
            // fail a session whose end the operator already chose.
            return;
        }
        try {
            stdinOut.write(text.getBytes(StandardCharsets.UTF_8));
            stdinOut.flush();
        } catch (IOException e) {
            throw new DockerUnavailableException("the exec stdin is already closed", e);
        }
    }

    @Override
    public void closeInput() {
        if (stdinClosed.compareAndSet(false, true)) {
            StreamCallback.closeQuietly(stdinOut);
        }
    }

    @Override
    public void cancel() {
        cancelled.set(true);
        closeInput();
        if (callback != null) {
            callback.close();
        }
    }

    @Override
    public void close() {
        cancel();
        // The attach is over; the read end of the stdin pipe has no reader left to feed.
        StreamCallback.closeQuietly(stdinIn);
        Thread current = watcher;
        if (current != null) {
            current.interrupt();
        }
    }

    private boolean isCancelled() {
        return cancelled.get() || controlPlaneCancelled.getAsBoolean();
    }

    /**
     * Polls the control plane's stop signal. The watcher exists because an interactive process waiting for
     * input produces no frames to notice a cancel on; closing the callback closes the HTTP response under
     * the engine reader, which is what actually stops the stream.
     */
    private void watchForCancel() {
        try {
            while (!isCancelled()) {
                Thread.sleep(EXEC_CANCEL_POLL_MILLIS);
            }
            if (callback != null) {
                callback.close();
            }
            closeInput();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Reads the code the engine recorded for the process. After an attach stream ends the engine may need
     * a moment to mark the exec finished, so the answer is polled; a cancellation that took the record away
     * gets {@code fallback}, while an ordinary completion with no code is an engine failure.
     */
    private int inspectExit(Integer fallback) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(EXEC_INSPECT_TIMEOUT_MILLIS);
        RuntimeException lastFailure = null;
        while (true) {
            try {
                var inspected = clients.listing().inspectExecCmd(execId).exec();
                Long code = inspected.getExitCodeLong();
                if (code != null) {
                    return code.intValue();
                }
                if (fallback != null && Boolean.FALSE.equals(inspected.isRunning())) {
                    return fallback;
                }
            } catch (RuntimeException e) {
                // swallow: held in lastFailure and thrown below if the deadline expires first.
                lastFailure = e;
            }
            if (System.nanoTime() >= deadline) {
                return unreadable(fallback, lastFailure);
            }
            try {
                Thread.sleep(EXEC_INSPECT_POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return interrupted(fallback, e);
            }
        }
    }

    private static int unreadable(Integer fallback, RuntimeException lastFailure) {
        if (fallback != null) {
            return fallback;
        }
        throw new DockerUnavailableException(
                "the local docker engine did not report the exit code of the exec", lastFailure);
    }

    private static int interrupted(Integer fallback, InterruptedException failure) {
        if (fallback != null) {
            return fallback;
        }
        throw new DockerUnavailableException("the exit code read was interrupted", failure);
    }

    private void reportExit(int code) {
        if (exitReported.compareAndSet(false, true)) {
            exit.accept(code);
        }
    }
}
