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
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerListRequest;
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
 *
 * <p>The per-stream state lives in {@link DockerLogStreamAdapter} and {@link DockerExecSessionAdapter}; this class
 * keeps the request paths and the deadlines.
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
        DockerLogStreamAdapter stream = new DockerLogStreamAdapter(agent, session, requestId, listener);
        session.stageDockerLog(requestId, stream);
        try {
            session.send(MsgType.DOCKER_LOG_OPEN, open);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDockerLog(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        if (!follow) {
            stream.armSnapshotDeadline(snapshotLogTimeoutMillis);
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
        DockerExecSessionAdapter exec = new DockerExecSessionAdapter(agent, session, requestId, listener);
        session.stageDockerExec(requestId, exec);
        try {
            session.send(MsgType.DOCKER_EXEC_OPEN, open);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDockerExec(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        return exec;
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
