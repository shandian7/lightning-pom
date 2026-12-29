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
package com.lightningpom.agent.session;

import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.MsgType;
import java.util.function.BooleanSupplier;

/** The stdin pump and the frames one interactive exec sends: split output, exit, failure, and the stop. */
final class DockerExecFrames {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private DockerExecFrames() {}

    /**
     * Writes queued stdin commands on one thread, preserving the order the control plane sent them. A write can
     * block for as long as the process refuses to read; parking here keeps that cost off both the socket and
     * the engine callback threads. The session is borrowed from the shared exec state, which owns its close.
     */
    @SuppressWarnings("PMD.CloseResource")
    static void pumpStdin(ActiveExecState exec) {
        DockerDaemon.ExecSession session = exec.session;
        if (session == null) {
            return;
        }
        try {
            writeQueuedCommands(exec, session);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            rememberStdinFailure(exec, session, e);
        }
    }

    /** Drains the queue in order until the session ends or the input is closed. */
    private static void writeQueuedCommands(ActiveExecState exec, DockerDaemon.ExecSession session)
            throws InterruptedException {
        while (true) {
            ActiveExecState.StdinCommand command = exec.stdin.take();
            if (command.text() != null) {
                exec.stdinBytes.addAndGet(-command.text().length());
            }
            if (exec.ended || exec.cancelled.get()) {
                return;
            }
            if (command.endOfInput()) {
                session.closeInput();
                return;
            }
            session.input(command.text());
        }
    }

    private static void rememberStdinFailure(
            ActiveExecState exec, DockerDaemon.ExecSession session, RuntimeException failure) {
        if (exec.ended || exec.cancelled.get()) {
            return;
        }
        // The process stopped accepting input while the session was live. Remember the cause so the run
        // sends one failure frame instead of an EXIT that would claim a clean process end.
        exec.stdinFailure = failure;
        try {
            session.cancel();
        } catch (RuntimeException cancelFailure) {
            LOG.log(
                    System.Logger.Level.DEBUG,
                    () -> "could not cancel exec " + exec.requestId + " after a stdin failure: "
                            + cancelFailure.getClass().getSimpleName());
        }
    }

    /**
     * Splits one engine frame at the protocol's output ceiling, never between the halves of a surrogate pair.
     * The engine emits bytes and does not know the session's frame budget; the worker is where that budget is.
     */
    static void emitExec(
            AgentFrameSender sender,
            BooleanSupplier closing,
            String requestId,
            ActiveExecState exec,
            DockerDaemon.ExecOutput output) {
        String text = output.text();
        int start = 0;
        while (start < text.length()) {
            if (closing.getAsBoolean() || exec.ended || exec.cancelled.get() || exec.sendFailed) {
                return;
            }
            int end = Math.min(start + DockerExecOutput.MAX_TEXT_CHARS, text.length());
            if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
                end--;
            }
            String part = text.substring(start, end);
            start = end;
            if (part.isEmpty()) {
                continue;
            }
            try {
                sender.send(MsgType.DOCKER_EXEC_OUTPUT, new DockerExecOutput(requestId, output.stream(), part));
            } catch (RuntimeException e) {
                // The session's send path is gone. Stopping the engine stream is the only useful answer; there
                // is no channel left for a failure frame either.
                exec.sendFailed = true;
                Failures.rethrow(e);
            }
        }
    }

    /** Sends the one frame that ends a session normally, unless the session or the send path is already gone. */
    static void sendExit(AgentFrameSender sender, BooleanSupplier closing, String requestId, ActiveExecState exec) {
        if (closing.getAsBoolean() || exec.ended || exec.sendFailed) {
            return;
        }
        Integer code = exec.exitCode.get();
        try {
            sender.send(
                    MsgType.DOCKER_EXEC_EXIT,
                    new DockerExecExit(requestId, code == null ? DockerExecExit.UNKNOWN_EXIT_CODE : code));
        } catch (RuntimeException e) {
            exec.sendFailed = true;
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the exit of exec " + requestId);
        }
    }

    static void sendFailure(
            AgentFrameSender sender,
            BooleanSupplier closing,
            String requestId,
            ActiveExecState exec,
            RuntimeException failure) {
        if (closing.getAsBoolean() || exec.ended || exec.sendFailed) {
            return;
        }
        try {
            sender.send(MsgType.DOCKER_FAILED, DockerFailureClassifier.failure(requestId, failure));
        } catch (RuntimeException e) {
            exec.sendFailed = true;
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the failure of exec " + requestId);
        }
    }

    /**
     * Stops one session from any thread. Both switches are set before the engine is touched: a cancel that
     * arrived while the session was still being opened must be visible to the task that is about to start it.
     * The borrowed session is cancelled here; its owning task still closes it.
     */
    @SuppressWarnings("PMD.CloseResource")
    static void stopExec(ActiveExecState exec) {
        exec.cancelled.set(true);
        DockerDaemon.ExecSession session = exec.session;
        if (session != null) {
            try {
                session.cancel();
            } catch (RuntimeException e) {
                LOG.log(
                        System.Logger.Level.DEBUG,
                        () -> "could not cancel exec " + exec.requestId + ": "
                                + e.getClass().getSimpleName());
            }
        }
        Thread pump = exec.stdinPump;
        if (pump != null) {
            pump.interrupt();
        }
    }
}
