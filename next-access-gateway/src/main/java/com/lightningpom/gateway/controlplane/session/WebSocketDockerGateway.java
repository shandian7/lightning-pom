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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.DockerRejectedException.Reason;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerListRequest;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullAuth;
import com.lightningpom.protocol.DockerPullCancel;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullRequest;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.DockerResource;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.MsgType;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asks the machine that already holds a session; the control plane never dials a Docker socket itself.
 *
 * <p>The capability is checked before a frame is sent. An agent that never advertised {@code docker} would
 * ignore the request, and the operator would wait for a timeout to learn what the platform could see at
 * once - the same reason command abort is refused rather than sent to an agent that cannot read it.
 *
 * <p>Ten seconds is the platform's own deadline, not the engine's: a listing is a handful of local HTTP
 * calls, and a machine that cannot answer in ten seconds is a machine an operator needs an error about,
 * not a spinner.
 */
public class WebSocketDockerGateway implements DockerGateway {

    private static final Logger log = LoggerFactory.getLogger(WebSocketDockerGateway.class);

    static final long TIMEOUT_MILLIS = 10_000;

    /**
     * Actions get longer than reads because {@code docker stop} waits for the container's own grace period
     * (ten seconds by default) before it reports success; timing out at the read deadline would call a
     * perfectly ordinary stop a failure.
     */
    static final long ACTION_TIMEOUT_MILLIS = 30_000;

    /**
     * A pull is measured in layers and bandwidth, not in engine calls: fifteen minutes is where the platform
     * stops waiting and calls it timed out. The agent's transport has its own ten-minute socket ceiling; this
     * one is the umbrella over it, so a pull that stops sending ticks at all is still answered.
     */
    static final long PULL_TIMEOUT_MILLIS = 15 * 60_000;

    /**
     * A snapshot is a bounded answer, so it gets a deadline; a followed stream does not, because a quiet
     * container is a healthy stream and the platform's clock cannot tell silence from a dead engine. Thirty
     * seconds is the action deadline, not the list one: a large tail still has to come through the engine and
     * the session, while a list is a handful of local HTTP calls.
     */
    static final long SNAPSHOT_LOG_TIMEOUT_MILLIS = 30_000;

    /** The reason a snapshot reports when its deadline expires; the short vocabulary shared with agent codes. */
    static final String LOG_TIMED_OUT = Reason.TIMED_OUT.name();

    /**
     * The session lookup, injectable so a unit test can hand the gateway a session built on a transport it
     * owns. The public constructor is the production wiring.
     */
    private final Function<AgentId, Optional<AgentSession>> sessions;

    /** How long a snapshot may wait for its closing frame; the follow mode ignores it. */
    private final long snapshotLogTimeoutMillis;

    public WebSocketDockerGateway(AgentSessionHandler handler) {
        this(handler::sessionFor);
    }

    WebSocketDockerGateway(Function<AgentId, Optional<AgentSession>> sessions) {
        this(sessions, SNAPSHOT_LOG_TIMEOUT_MILLIS);
    }

    /** The timeout is injectable so a test can watch a snapshot expire without waiting thirty seconds. */
    WebSocketDockerGateway(Function<AgentId, Optional<AgentSession>> sessions, long snapshotLogTimeoutMillis) {
        this.sessions = sessions;
        this.snapshotLogTimeoutMillis = snapshotLogTimeoutMillis;
    }

    @Override
    public DockerListing<DockerContainersResult.Container> containers(AgentRecord agent) {
        return items(agent, DockerResource.CONTAINERS, DockerContainersResult.Container.class);
    }

    @Override
    public DockerListing<DockerImagesResult.Image> images(AgentRecord agent) {
        return items(agent, DockerResource.IMAGES, DockerImagesResult.Image.class);
    }

    @Override
    public DockerListing<DockerNetworksResult.Network> networks(AgentRecord agent) {
        return items(agent, DockerResource.NETWORKS, DockerNetworksResult.Network.class);
    }

    @Override
    public DockerListing<DockerVolumesResult.Volume> volumes(AgentRecord agent) {
        return items(agent, DockerResource.VOLUMES, DockerVolumesResult.Volume.class);
    }

    @Override
    public DockerLogStream openLogs(
            AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
        Objects.requireNonNull(listener, "listener");
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        // Built before the waiter exists: a tail or id the record refuses must not leave a staged stream behind.
        DockerLogOpen open = new DockerLogOpen(requestId, containerId, tail, follow);
        LogStream stream = new LogStream(agent, session, requestId, listener);
        session.stageDockerLog(requestId, stream);
        try {
            session.send(MsgType.DOCKER_LOG_OPEN, open);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDockerLog(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        if (!follow) {
            armSnapshotDeadline(session, requestId, stream);
        }
        return stream;
    }

    @Override
    public DockerExec openExec(
            AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
        Objects.requireNonNull(listener, "listener");
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        // Built before the waiter exists: an argv or user the record refuses must not leave a staged session behind.
        DockerExecOpen open = new DockerExecOpen(requestId, containerId, command, user);
        ExecSession exec = new ExecSession(agent, session, requestId, listener);
        session.stageDockerExec(requestId, exec);
        try {
            session.send(MsgType.DOCKER_EXEC_OPEN, open);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDockerExec(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        return exec;
    }

    /**
     * Gives a snapshot its one deadline. A follow stream is not armed: it ends when the container stops, the
     * caller closes the handle, or the session dies, and none of those is a clock this gateway owns.
     */
    private void armSnapshotDeadline(AgentSession session, String requestId, LogStream stream) {
        CompletableFuture.delayedExecutor(snapshotLogTimeoutMillis, TimeUnit.MILLISECONDS)
                .execute(() -> {
                    // The session answers whether this deadline won: a stream that already closed, failed or was
                    // cancelled by its caller is gone from the map, and its listener must not hear a second terminal.
                    if (session.failDockerLog(requestId, LOG_TIMED_OUT)) {
                        log.warn(
                                "agent {} did not finish the container log snapshot within {}ms; cancelled request {}",
                                stream.agent.name(),
                                snapshotLogTimeoutMillis,
                                requestId);
                        cancelLog(session, requestId);
                    }
                });
    }

    /**
     * One open log stream: the caller's listener and the state that makes one terminal final. The gateway's
     * chunk and close frames share this object, so a chunk that raced a close is dropped rather than delivered
     * after the listener was told the stream ended.
     */
    private final class LogStream extends DockerLogStream implements DockerLogListener {

        private final AgentRecord agent;
        private final AgentSession session;
        private final String requestId;
        private final DockerLogListener listener;
        private final AtomicBoolean finished = new AtomicBoolean();

        private LogStream(AgentRecord agent, AgentSession session, String requestId, DockerLogListener listener) {
            this.agent = agent;
            this.session = session;
            this.requestId = requestId;
            this.listener = listener;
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
                log.warn(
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
                log.warn(
                        "a docker log listener for agent {} threw on the stream {}; the stream is abandoned",
                        agent.name(),
                        event,
                        e);
            }
        }
    }

    /**
     * One open exec session: the caller's listener, its stdin, and the state that makes one terminal final. The
     * gateway's output and exit frames share this object, so output that raced an exit is dropped rather than
     * delivered after the listener was told the process ended.
     */
    private final class ExecSession extends DockerExec implements DockerExecListener {

        private final AgentRecord agent;
        private final AgentSession session;
        private final String requestId;
        private final DockerExecListener listener;
        private final AtomicBoolean finished = new AtomicBoolean();

        private ExecSession(AgentRecord agent, AgentSession session, String requestId, DockerExecListener listener) {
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
                log.warn(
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
                log.warn(
                        "a docker exec listener for agent {} threw on the session {}; the session is abandoned",
                        agent.name(),
                        event,
                        e);
            }
        }
    }

    @Override
    public void act(AgentRecord agent, DockerContainerAction action, String containerId, boolean force) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<DockerActionResult> future = session.stageDockerAction(requestId);
        try {
            session.send(MsgType.DOCKER_ACTION_REQUEST, new DockerActionRequest(requestId, action, containerId, force));
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDockerAction(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }

        try {
            future.get(ACTION_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            session.abandonDockerAction(requestId);
            throw new DockerRejectedException(
                    Reason.TIMED_OUT,
                    "agent " + agent.name() + " did not answer the " + action + " request within "
                            + ACTION_TIMEOUT_MILLIS + "ms");
        } catch (InterruptedException e) {
            session.abandonDockerAction(requestId);
            Thread.currentThread().interrupt();
            throw new DockerRejectedException(Reason.TIMED_OUT, "interrupted while waiting for agent " + agent.name());
        } catch (ExecutionException e) {
            session.abandonDockerAction(requestId);
            if (e.getCause() instanceof DockerRejectedException rejected) {
                throw rejected;
            }
            throw new DockerRejectedException(
                    Reason.FAILED, "agent " + agent.name() + " failed the " + action + " request");
        }
    }

    @Override
    public void pull(
            AgentRecord agent,
            String image,
            String registryHost,
            DockerRegistryCredentials credentials,
            Consumer<DockerPullProgress> progress) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<DockerPullResult> future = session.stageDockerPull(requestId, progress);
        DockerPullAuth auth =
                credentials == null ? null : new DockerPullAuth(credentials.username(), credentials.secret());
        try {
            session.send(MsgType.DOCKER_PULL_REQUEST, new DockerPullRequest(requestId, image, auth, registryHost));
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDockerPull(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }

        try {
            future.get(PULL_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            session.abandonDockerPull(requestId);
            cancelPull(session, requestId);
            throw new DockerRejectedException(
                    Reason.TIMED_OUT,
                    "agent " + agent.name() + " did not finish pulling " + image + " within " + PULL_TIMEOUT_MILLIS
                            + "ms");
        } catch (InterruptedException e) {
            session.abandonDockerPull(requestId);
            cancelPull(session, requestId);
            Thread.currentThread().interrupt();
            throw new DockerRejectedException(Reason.TIMED_OUT, "interrupted while waiting for agent " + agent.name());
        } catch (ExecutionException e) {
            session.abandonDockerPull(requestId);
            if (e.getCause() instanceof DockerRejectedException rejected) {
                if (rejected.reason() == Reason.TIMED_OUT) {
                    cancelPull(session, requestId);
                }
                throw rejected;
            }
            cancelPull(session, requestId);
            throw new DockerRejectedException(Reason.FAILED, "agent " + agent.name() + " failed the image pull");
        }
    }

    @Override
    public void removeImage(AgentRecord agent, String image, boolean force) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<DockerImageRemoveResult> future = session.stageDockerImageRemove(requestId);
        try {
            session.send(MsgType.DOCKER_IMAGE_REMOVE_REQUEST, new DockerImageRemoveRequest(requestId, image, force));
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDockerImageRemove(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }

        try {
            future.get(ACTION_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            session.abandonDockerImageRemove(requestId);
            throw new DockerRejectedException(
                    Reason.TIMED_OUT,
                    "agent " + agent.name() + " did not answer the image removal within " + ACTION_TIMEOUT_MILLIS
                            + "ms");
        } catch (InterruptedException e) {
            session.abandonDockerImageRemove(requestId);
            Thread.currentThread().interrupt();
            throw new DockerRejectedException(Reason.TIMED_OUT, "interrupted while waiting for agent " + agent.name());
        } catch (ExecutionException e) {
            session.abandonDockerImageRemove(requestId);
            if (e.getCause() instanceof DockerRejectedException rejected) {
                throw rejected;
            }
            throw new DockerRejectedException(Reason.FAILED, "agent " + agent.name() + " failed the image removal");
        }
    }

    /**
     * Tells the machine to stop a pull nobody waits for any more. Best effort: the socket may already be the
     * reason this was reached, and a cancel that cannot be sent changes nothing the caller has not already been
     * told. An agent that predates the frame ignores it, which is why this is an optimisation rather than a
     * guarantee.
     */
    private static void cancelPull(AgentSession session, String requestId) {
        try {
            session.send(MsgType.DOCKER_PULL_CANCEL, new DockerPullCancel(requestId));
        } catch (UncheckedIOException bestEffortFailure) {
            // The transport is gone; the same close that lost this frame has already ended the pull.

            System.getLogger(WebSocketDockerGateway.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * Best effort, for the same reason as a pull cancel: the socket may be why this was reached. An agent that
     * already closed the stream ignores the frame.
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

    /** The session a request may be sent on: live, and one that advertised docker. */
    private AgentSession live(AgentRecord agent) {
        AgentSession session = sessions.apply(agent.id())
                .filter(AgentSession::isAuthenticated)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));
        if (!session.supportsDocker()) {
            throw new DockerRejectedException(
                    Reason.NOT_SUPPORTED,
                    "agent " + agent.name() + " did not advertise the docker capability, so no request was sent");
        }
        return session;
    }

    private <T> DockerListing<T> items(AgentRecord agent, DockerResource resource, Class<T> element) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<AgentSession.DockerListAnswer> future = session.stageDocker(requestId);
        try {
            session.send(MsgType.DOCKER_LIST_REQUEST, new DockerListRequest(requestId, resource));
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDocker(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }

        AgentSession.DockerListAnswer answer =
                DockerAwait.answer(agent, resource, future, TIMEOUT_MILLIS, () -> session.abandonDocker(requestId));

        List<T> out = DockerAwait.cast(agent, resource, answer.resource(), answer.items(), element);
        if (answer.truncated()) {
            log.warn(
                    "agent {} truncated its {} list at {} rows; the session frame could not carry the rest",
                    agent.name(),
                    resource,
                    out.size());
        }
        return new DockerListing<>(out, answer.truncated());
    }
}
