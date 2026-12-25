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
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.core.service.ServiceRejectedException;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ServiceAction;
import com.lightningpom.protocol.ServiceActionResult;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.ServiceLogAction;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceLogResult;
import com.lightningpom.protocol.ServiceSnapshotFrame;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Pushes service definitions and desired states to the machine that holds a session, and waits for the
 * agent's own answer. The control plane never runs a process and never assumes an offline agent received a frame:
 * the definition row is the truth, this gateway only delivers it.
 *
 * <p>Ten seconds is the platform's own deadline. A definition is cached in memory and an action either starts a
 * process or refuses with a reason, so an agent that cannot answer in ten seconds is a machine an operator needs
 * an error about, not a spinner. A closed socket or a missed deadline is {@link AgentUnreachableException}, which
 * the definition writers treat as "recorded, not yet delivered"; an agent's explicit nack is a
 * {@link ServiceRejectedException}, which is the one refusal a write must not swallow.
 */
public class WebSocketServiceGateway implements ServiceGateway {

    static final long TIMEOUT_MILLIS = 10_000;

    /** Injectable so a unit test can hand the gateway a session built on a transport it owns. */
    private final Function<AgentId, Optional<AgentSession>> sessions;

    public WebSocketServiceGateway(AgentSessionHandler handler) {
        this(handler::sessionFor);
    }

    WebSocketServiceGateway(Function<AgentId, Optional<AgentSession>> sessions) {
        this.sessions = sessions;
    }

    @Override
    public void deliverDefinition(AgentRecord agent, ServiceDefinitionPayload payload) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<ServiceDefinitionAck> future = session.stageServiceDefinition(requestId);
        ServiceDefinitionFrame frame =
                new ServiceDefinitionFrame(requestId, payload.serviceId(), payload.version(), false, payload);
        try {
            session.send(MsgType.SERVICE_DEFINITION, frame);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonServiceDefinition(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        ServiceDefinitionAck answer =
                await(future, agent, "definition request", () -> session.abandonServiceDefinition(requestId));
        if (!answer.accepted()) {
            throw new ServiceRejectedException("agent " + agent.name() + " refused definition version "
                    + payload.version() + ": " + answer.reason());
        }
    }

    /**
     * A delete is best-effort in a different way than an upsert: there is nothing on an agent that cannot run
     * services to forget, and a missing session is the reconcile's problem (the row is already gone). So this
     * method returns without an answer instead of raising an unreachable agent about a service the machine may
     * never have held.
     */
    @Override
    public void deleteDefinition(AgentRecord agent, String serviceId, long version) {
        Optional<AgentSession> found = sessions.apply(agent.id())
                .filter(AgentSession::isAuthenticated)
                .filter(AgentSession::supportsProcessRun);
        if (found.isEmpty()) {
            return;
        }
        AgentSession session = found.get();
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<ServiceDefinitionAck> future = session.stageServiceDefinition(requestId);
        ServiceDefinitionFrame frame = new ServiceDefinitionFrame(requestId, serviceId, version, true, null);
        try {
            session.send(MsgType.SERVICE_DEFINITION, frame);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonServiceDefinition(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        ServiceDefinitionAck answer =
                await(future, agent, "delete request", () -> session.abandonServiceDefinition(requestId));
        if (!answer.accepted()) {
            throw new ServiceRejectedException(
                    "agent " + agent.name() + " refused to forget service " + serviceId + ": " + answer.reason());
        }
    }

    /**
     * Names the complete set of definitions after a reconcile. There is no answer to wait for: the agent's next
     * report or the operator's next read shows the effect, and a lost snapshot is re-sent on the next connect.
     */
    @Override
    public void deliverSnapshot(AgentRecord agent, List<String> serviceIds) {
        Optional<AgentSession> found = sessions.apply(agent.id())
                .filter(AgentSession::isAuthenticated)
                .filter(AgentSession::supportsProcessRun);
        if (found.isEmpty()) {
            return;
        }
        try {
            found.get().send(MsgType.SERVICE_SNAPSHOT, new ServiceSnapshotFrame(serviceIds));
        } catch (UncheckedIOException | IllegalStateException gone) {
            // Best-effort by design: the next connect names the set again.

            System.getLogger(WebSocketServiceGateway.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", gone);
        }
    }

    @Override
    public void control(AgentRecord agent, String serviceId, ServiceAction action) {
        AgentSession session = live(agent);
        String requestId = UUID.randomUUID().toString();
        CompletableFuture<ServiceActionResult> future = session.stageServiceAction(requestId);
        ServiceDesiredStateFrame frame = new ServiceDesiredStateFrame(requestId, serviceId, action);
        try {
            session.send(MsgType.SERVICE_DESIRED_STATE, frame);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonServiceAction(requestId);
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        ServiceActionResult answer =
                await(future, agent, action + " request", () -> session.abandonServiceAction(requestId));
        if (!answer.accepted()) {
            throw new ServiceRejectedException("agent " + agent.name() + " refused to " + action + " service "
                    + serviceId + ": " + answer.reason());
        }
    }

    @Override
    public ServiceLogTail tailLogs(AgentRecord agent, String serviceId, int tailLines) {
        ServiceLogResult answer = log(
                agent,
                new ServiceLogRequest(UUID.randomUUID().toString(), serviceId, ServiceLogAction.TAIL, tailLines));
        return new ServiceLogTail(answer.text(), answer.truncated(), answer.lines());
    }

    @Override
    public int clearLogs(AgentRecord agent, String serviceId) {
        ServiceLogResult answer =
                log(agent, new ServiceLogRequest(UUID.randomUUID().toString(), serviceId, ServiceLogAction.CLEAR, 0));
        return answer.clearedFiles();
    }

    private ServiceLogResult log(AgentRecord agent, ServiceLogRequest request) {
        AgentSession session = live(agent);
        CompletableFuture<ServiceLogResult> future = session.stageServiceLog(request.requestId());
        try {
            session.send(MsgType.SERVICE_LOG_REQUEST, request);
        } catch (UncheckedIOException | IllegalStateException e) {
            session.abandonServiceLog(request.requestId());
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", e);
        }
        ServiceLogResult answer = await(
                future, agent, request.action() + " log request", () -> session.abandonServiceLog(request.requestId()));
        if (!answer.accepted()) {
            throw new ServiceRejectedException(
                    "agent " + agent.name() + " refused the " + request.action() + " log request: " + answer.reason());
        }
        if (answer.action() != request.action() || !answer.serviceId().equals(request.serviceId())) {
            throw new ServiceRejectedException("agent " + agent.name() + " answered a different log request");
        }
        return answer;
    }

    private AgentSession live(AgentRecord agent) {
        return sessions.apply(agent.id())
                .filter(AgentSession::isAuthenticated)
                .filter(AgentSession::supportsProcessRun)
                .orElseThrow(() ->
                        new AgentUnreachableException("agent " + agent.name() + " holds no live process.run session"));
    }

    private static <T> T await(CompletableFuture<T> future, AgentRecord agent, String what, Runnable abandon) {
        try {
            return future.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            abandon.run();
            throw new AgentUnreachableException(
                    "agent " + agent.name() + " did not answer the " + what + " within " + TIMEOUT_MILLIS + "ms", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            abandon.run();
            throw new AgentUnreachableException("interrupted while waiting for agent " + agent.name(), e);
        } catch (ExecutionException e) {
            abandon.run();
            if (e.getCause() instanceof AgentUnreachableException gone) {
                throw gone;
            }
            throw new AgentUnreachableException("agent " + agent.name() + " failed the " + what, e.getCause());
        }
    }
}
