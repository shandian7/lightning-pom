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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerRejectedException.Reason;
import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.MsgType;
import java.io.UncheckedIOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One open exec session: the caller's listener, its stdin, and the state that makes one terminal final.
 *
 * <p>Extracted from {@link WebSocketDockerGateway}; the gateway's output and exit frames share this object, so
 * output that raced an exit is dropped rather than delivered after the listener was told the process ended.
 */
final class DockerExecSessionAdapter extends DockerExec implements DockerExecListener {

    private static final Logger LOG = LoggerFactory.getLogger(WebSocketDockerGateway.class);

    private final AgentRecord agent;
    private final AgentSession session;
    private final String requestId;
    private final DockerExecListener listener;
    private final AtomicBoolean finished = new AtomicBoolean();

    DockerExecSessionAdapter(AgentRecord agent, AgentSession session, String requestId, DockerExecListener listener) {
        this.agent = agent;
        this.session = session;
        this.requestId = requestId;
        this.listener = listener;
    }

    @Override
    public synchronized void output(DockerExecStream stream, String text) {
        if (finished.get()) {
            return;
        }
        try {
            listener.output(stream, text);
        } catch (RuntimeException e) {
            // A listener that cannot take one frame cannot take the session; stopping it keeps the session's
            // frame pump alive and tells the machine to stop working for nobody.
            LOG.warn(
                    "a docker exec listener for agent {} threw while receiving output; stopping the session",
                    agent.name(),
                    e);
            close();
        }
    }

    @Override
    public void exit(int exitCode) {
        if (beginTerminal()) {
            deliver(() -> listener.exit(exitCode), "exit");
        }
    }

    @Override
    public void failed(String reason) {
        if (beginTerminal()) {
            deliver(() -> listener.failed(reason), "failure");
        }
    }

    @Override
    public void input(String text) {
        if (finished.get()) {
            return;
        }
        // The record validates the text; writing into a session that just ended is not an error, so the
        // finished check above is the only refusal this needs.
        sendOrFail(MsgType.DOCKER_EXEC_INPUT, new DockerExecInput(requestId, text));
    }

    @Override
    public void closeInput() {
        if (finished.get()) {
            return;
        }
        sendOrFail(MsgType.DOCKER_EXEC_CLOSE, new DockerExecClose(requestId));
    }

    @Override
    public void close() {
        if (beginTerminal()) {
            session.abandonDockerExec(requestId);
            cancelExec(session, requestId);
        }
    }

    /**
     * Marks the one terminal, holding the monitor the output callback holds: a close or exit that returns
     * cannot be followed by an output that already passed its own check.
     */
    private boolean beginTerminal() {
        synchronized (this) {
            return !finished.getAndSet(true);
        }
    }

    /**
     * A frame that cannot be written means the socket is gone; the session close already failed every waiter,
     * but a caller typing into a session that closed under it gets the same answer either way.
     */
    private void sendOrFail(MsgType type, Object body) {
        try {
            session.send(type, body);
        } catch (UncheckedIOException | IllegalStateException e) {
            failed(Reason.SESSION_GONE.name());
        }
    }

    /** The listener is the caller's code and runs on the session thread, so its own failure cannot escape. */
    private void deliver(Runnable callback, String event) {
        try {
            callback.run();
        } catch (RuntimeException e) {
            LOG.warn(
                    "a docker exec listener for agent {} threw on the session {}; the session is abandoned",
                    agent.name(),
                    event,
                    e);
        }
    }

    /**
     * Stops one exec session on the machine. Best effort, for the same reason as a log cancel: the socket may be
     * why this was reached, and an agent that already ended the process ignores the frame.
     */
    private static void cancelExec(AgentSession session, String requestId) {
        try {
            session.send(MsgType.DOCKER_EXEC_CANCEL, new DockerExecCancel(requestId));
        } catch (UncheckedIOException | IllegalStateException bestEffortFailure) {
            // The transport is gone; the session close that lost this frame already ended the process.

            System.getLogger(WebSocketDockerGateway.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
