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
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.MsgType;
import java.io.UncheckedIOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One open log stream: the caller's listener and the state that makes one terminal final.
 *
 * <p>Extracted from {@link WebSocketDockerGateway}; the gateway's chunk and close frames share this object, so a
 * chunk that raced a close is dropped rather than delivered after the listener was told the stream ended. The
 * logger keeps the gateway's category because these lines are its own story.
 */
final class DockerLogStreamAdapter extends DockerLogStream implements DockerLogListener {

    private static final Logger LOG = LoggerFactory.getLogger(WebSocketDockerGateway.class);

    private final AgentRecord agent;
    private final AgentSession session;
    private final String requestId;
    private final DockerLogListener listener;
    private final AtomicBoolean finished = new AtomicBoolean();

    DockerLogStreamAdapter(AgentRecord agent, AgentSession session, String requestId, DockerLogListener listener) {
        this.agent = agent;
        this.session = session;
        this.requestId = requestId;
        this.listener = listener;
    }

    /**
     * Gives a snapshot its one deadline. A follow stream is not armed: it ends when the container stops, the
     * caller closes the handle, or the session dies, and none of those is a clock this gateway owns.
     */
    void armSnapshotDeadline(long timeoutMillis) {
        CompletableFuture.delayedExecutor(timeoutMillis, TimeUnit.MILLISECONDS).execute(() -> {
            // The session answers whether this deadline won: a stream that already closed, failed or was
            // cancelled by its caller is gone from the map, and its listener must not hear a second terminal.
            if (session.failDockerLog(requestId, WebSocketDockerGateway.LOG_TIMED_OUT)) {
                LOG.warn(
                        "agent {} did not finish the container log snapshot within {}ms; cancelled request {}",
                        agent.name(),
                        timeoutMillis,
                        requestId);
                cancelLog(session, requestId);
            }
        });
    }

    @Override
    public synchronized void chunk(String text) {
        if (finished.get()) {
            return;
        }
        try {
            listener.chunk(text);
        } catch (RuntimeException e) {
            // A listener that cannot take one chunk cannot take the stream; stopping it keeps the session's
            // frame pump alive and tells the machine to stop working for nobody.
            LOG.warn(
                    "a docker log listener for agent {} threw while receiving a chunk; stopping the stream",
                    agent.name(),
                    e);
            close();
        }
    }

    @Override
    public void closed(DockerLogCloseReason reason) {
        if (finished.compareAndSet(false, true)) {
            deliver(() -> listener.closed(reason), "close");
        }
    }

    @Override
    public void failed(String reason) {
        if (finished.compareAndSet(false, true)) {
            deliver(() -> listener.failed(reason), "failure");
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            // The monitor is the chunk's own, so a close that returns cannot be followed by a chunk that
            // already passed the flag check. Re-entrant because a listener that throws closes its own stream.
            if (!finished.compareAndSet(false, true)) {
                return;
            }
        }
        session.abandonDockerLog(requestId);
        cancelLog(session, requestId);
    }

    /** The listener is the caller's code and runs on the session thread, so its own failure cannot escape. */
    private void deliver(Runnable callback, String event) {
        try {
            callback.run();
        } catch (RuntimeException e) {
            LOG.warn(
                    "a docker log listener for agent {} threw on the stream {}; the stream is abandoned",
                    agent.name(),
                    event,
                    e);
        }
    }

    /**
     * Best effort: the socket may be why this was reached, and an agent that already closed the stream ignores
     * the frame.
     */
    private static void cancelLog(AgentSession session, String requestId) {
        try {
            session.send(MsgType.DOCKER_LOG_CANCEL, new DockerLogCancel(requestId));
        } catch (UncheckedIOException | IllegalStateException bestEffortFailure) {
            // The transport is gone; the session close that lost this frame already ended the stream.

            System.getLogger(WebSocketDockerGateway.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
