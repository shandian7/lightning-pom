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
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.DockerRejectedException.Reason;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmListRequest;
import com.lightningpom.protocol.SwarmLogOpen;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmResource;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceActionRequest;
import com.lightningpom.protocol.SwarmServiceActionResult;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServiceUpsertRequest;
import com.lightningpom.protocol.SwarmServiceUpsertResult;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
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
import java.util.function.Function;

/**
 * Asks the machine that already holds a session; the control plane never dials a Docker socket itself.
 *
 * <p>The capability is checked before a frame is sent. An agent that never advertised {@code docker.swarm}
 * would ignore the request, and the operator would wait for a timeout to learn what the platform could see at
 * once - the same reason command abort is refused rather than sent to an agent that cannot read it.
 *
 * <p>Ten seconds is the platform's own deadline, not the engine's: a Swarm listing is a handful of local HTTP
 * calls, and a machine that cannot answer in ten seconds is a machine an operator needs an error about, not a
 * spinner.
 */
public class WebSocketSwarmGateway implements DockerSwarmGateway {

    static final long TIMEOUT_MILLIS = 10_000;

    private static final System.Logger LOG = System.getLogger(WebSocketSwarmGateway.class.getName());

    /**
     * The session lookup, injectable so a unit test can hand the gateway a session built on a transport it
     * owns. The public constructor is the production wiring.
     */
    private final Function<AgentId, Optional<AgentSession>> sessions;

    public WebSocketSwarmGateway(AgentSessionHandler handler) {
        this(handler::sessionFor);
    }

    WebSocketSwarmGateway(Function<AgentId, Optional<AgentSession>> sessions) {
        this.sessions = sessions;
    }

    @Override
    public DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent) {
        return items(agent, SwarmResource.NODES, SwarmNodesResult.Node.class);
    }

    @Override
    public DockerListing<SwarmServicesResult.Service> services(AgentRecord agent) {
        return items(agent, SwarmResource.SERVICES, SwarmServicesResult.Service.class);
    }

    @Override
    public DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent) {
        return items(agent, SwarmResource.TASKS, SwarmTasksResult.Task.class);
    }

    @Override
    public void changeService(
            AgentRecord agent,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            long version) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<SwarmServiceActionResult> future = session.stageSwarmAction(requestId);
        SwarmServiceActionRequest request =
                new SwarmServiceActionRequest(requestId, action, serviceId, confirmName, image, version);
        SwarmServiceActionResult answer = exchange(agent, action, session, requestId, future, request);

        if (answer.action() != action || !answer.serviceId().equals(serviceId)) {
            // Correlated by an id we generated: a different action or id is an agent answering the wrong
            // question, not a race. Reporting success for somebody else's change would be worse than failing.
            throw new DockerRejectedException(
                    Reason.FAILED,
                    "agent " + agent.name() + " answered " + answer.action() + " " + answer.serviceId() + " while "
                            + action + " " + serviceId + " was asked");
        }
        // An acceptance is all the answer says; the new image is read back on the service list.
    }

    /**
     * Stages one swarm action through the session and waits for its answer. The correlation checks stay with the
     * callers: a service action is matched on the service id, a cluster action on the node, and folding those
     * into one predicate would make the two answers indistinguishable.
     */
    private SwarmServiceActionResult exchange(
            AgentRecord agent,
            SwarmServiceAction action,
            AgentSession session,
            String requestId,
            CompletableFuture<SwarmServiceActionResult> future,
            SwarmServiceActionRequest request) {
        try {
            session.send(MsgType.SWARM_SERVICE_ACTION_REQUEST, request);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonSwarmAction(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        try {
            return future.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            session.abandonSwarmAction(requestId);
            throw new DockerRejectedException(
                    Reason.TIMED_OUT,
                    "agent " + agent.name() + " did not answer the " + action + " request within " + TIMEOUT_MILLIS
                            + "ms");
        } catch (InterruptedException e) {
            session.abandonSwarmAction(requestId);
            Thread.currentThread().interrupt();
            throw new DockerRejectedException(Reason.TIMED_OUT, "interrupted while waiting for agent " + agent.name());
        } catch (ExecutionException e) {
            session.abandonSwarmAction(requestId);
            if (e.getCause() instanceof DockerRejectedException rejected) {
                throw rejected;
            }
            throw new DockerRejectedException(
                    Reason.FAILED, "agent " + agent.name() + " failed the " + action + " request");
        }
    }

    @Override
    public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<SwarmServiceActionResult> future = session.stageSwarmAction(requestId);
        SwarmServiceActionRequest request =
                new SwarmServiceActionRequest(requestId, action, null, null, null, null, args);
        SwarmServiceActionResult answer = exchange(agent, action, session, requestId, future, request);

        String expectedNode = switch (action) {
            case REMOVE_NODE, UPDATE_NODE -> args.nodeId();
            default -> null;
        };
        if (answer.action() != action || !Objects.equals(answer.nodeId(), expectedNode)) {
            // Correlated by an id we generated: a different action or target is an agent answering the wrong
            // question, not a race. Reporting success for somebody else's change would be worse than failing.
            throw new DockerRejectedException(
                    Reason.FAILED,
                    "agent " + agent.name() + " answered " + answer.action() + " while " + action + " was asked");
        }
    }

    @Override
    public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<SwarmServiceUpsertResult> future = session.stageSwarmUpsert(requestId);
        SwarmServiceUpsertRequest request =
                new SwarmServiceUpsertRequest(requestId, serviceId, serviceId == null ? null : version, spec);
        try {
            session.send(MsgType.SWARM_SERVICE_UPSERT_REQUEST, request);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonSwarmUpsert(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }

        SwarmServiceUpsertResult answer;
        try {
            answer = future.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            session.abandonSwarmUpsert(requestId);
            throw new DockerRejectedException(
                    Reason.TIMED_OUT,
                    "agent " + agent.name() + " did not answer the service upsert within " + TIMEOUT_MILLIS + "ms");
        } catch (InterruptedException e) {
            session.abandonSwarmUpsert(requestId);
            Thread.currentThread().interrupt();
            throw new DockerRejectedException(Reason.TIMED_OUT, "interrupted while waiting for agent " + agent.name());
        } catch (ExecutionException e) {
            session.abandonSwarmUpsert(requestId);
            if (e.getCause() instanceof DockerRejectedException rejected) {
                throw rejected;
            }
            throw new DockerRejectedException(Reason.FAILED, "agent " + agent.name() + " failed the service upsert");
        }

        if (answer.created() != (serviceId == null)) {
            // The engine either created when an update was asked for, or the other way round: the id we would
            // hand back is not the operation the caller made.
            throw new DockerRejectedException(
                    Reason.FAILED,
                    "agent " + agent.name() + " answered created=" + answer.created() + " while serviceId=" + serviceId
                            + " was asked");
        }
        return answer.serviceId();
    }

    @Override
    public DockerLogStream openLogs(
            AgentRecord agent,
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            DockerLogListener listener) {
        Objects.requireNonNull(listener, "listener");
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        // Built before the waiter exists: a bad id or tail must not leave a staged stream behind.
        SwarmLogOpen open = new SwarmLogOpen(requestId, target, targetId, tail, follow);
        SwarmLogStream stream = new SwarmLogStream(agent, session, requestId, listener);
        session.stageDockerLog(requestId, stream);
        try {
            session.send(MsgType.SWARM_LOG_OPEN, open);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonDockerLog(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        if (!follow) {
            armSnapshotDeadline(session, requestId, stream);
        }
        return stream;
    }

    /**
     * Gives a swarm log snapshot its one deadline. A follow stream is not armed: it ends when the engine closes
     * it, the caller closes the handle, or the session dies.
     */
    private void armSnapshotDeadline(AgentSession session, String requestId, SwarmLogStream stream) {
        CompletableFuture.delayedExecutor(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS).execute(() -> {
            if (session.failDockerLog(requestId, "TIMED_OUT")) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "agent " + stream.agent.name() + " did not finish the swarm log snapshot for " + requestId
                                + " within " + TIMEOUT_MILLIS + "ms");
                stream.close();
            }
        });
    }

    /**
     * One open swarm log stream: the caller's listener and the state that makes one terminal final. The stream
     * registers in the session's log map, so chunks and the close arrive through the same delivery path the
     * container log stream uses; only the cancel frame names the swarm group.
     */
    private final class SwarmLogStream extends DockerLogStream implements DockerLogListener {

        private final AgentRecord agent;
        private final AgentSession session;
        private final String requestId;
        private final DockerLogListener listener;
        private final AtomicBoolean finished = new AtomicBoolean();

        private SwarmLogStream(AgentRecord agent, AgentSession session, String requestId, DockerLogListener listener) {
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
                LOG.log(
                        System.Logger.Level.WARNING,
                        "a swarm log listener for agent " + agent.name()
                                + " threw while receiving a chunk; stopping the stream",
                        e);
                close();
            }
        }

        @Override
        public void closed(DockerLogCloseReason reason) {
            if (finished.compareAndSet(false, true)) {
                deliver(() -> listener.closed(reason));
            }
        }

        @Override
        public void failed(String reason) {
            if (finished.compareAndSet(false, true)) {
                deliver(() -> listener.failed(reason));
            }
        }

        @Override
        public void close() {
            synchronized (this) {
                if (!finished.compareAndSet(false, true)) {
                    return;
                }
            }
            session.abandonDockerLog(requestId);
            try {
                session.send(MsgType.SWARM_LOG_CANCEL, new DockerLogCancel(requestId));
            } catch (UncheckedIOException | IllegalStateException e) {
                // The socket is already gone; the stream the caller stopped needs no second answer.

                System.getLogger(WebSocketSwarmGateway.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", e);
            }
        }

        private void deliver(Runnable callback) {
            try {
                callback.run();
            } catch (RuntimeException e) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "a swarm log listener for agent " + agent.name() + " threw on stream " + requestId,
                        e);
            }
        }
    }

    private <T> DockerListing<T> items(AgentRecord agent, SwarmResource resource, Class<T> element) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<AgentSession.SwarmListAnswer> future = session.stageSwarm(requestId);
        try {
            session.send(MsgType.SWARM_LIST_REQUEST, new SwarmListRequest(requestId, resource));
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonSwarm(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }

        AgentSession.SwarmListAnswer answer =
                DockerAwait.answer(agent, resource, future, TIMEOUT_MILLIS, () -> session.abandonSwarm(requestId));

        List<T> out = DockerAwait.cast(agent, resource, answer.resource(), answer.items(), element);
        return new DockerListing<>(out, answer.truncated());
    }

    /**
     * The session a request may be sent on: live, and one that advertised the Swarm frames.
     *
     * <p>The capability says the agent knows the frames; it says nothing about this machine being a manager,
     * which is the engine's answer to give.
     */
    private AgentSession live(AgentRecord agent) {
        AgentSession session = sessions.apply(agent.id())
                .filter(AgentSession::isAuthenticated)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));
        if (!session.supportsSwarm()) {
            throw new DockerRejectedException(
                    Reason.NOT_SUPPORTED,
                    "agent " + agent.name() + " did not advertise the docker.swarm capability, so no request was sent");
        }
        return session;
    }
}
