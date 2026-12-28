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
import com.lightningpom.core.port.AgentSessionRegistry.Route;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.protocol.CommandAbort;
import com.lightningpom.protocol.DockerResource;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.SwarmResource;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.session.InvalidFrameException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/**
 * One authenticated-or-pending agent connection.
 *
 * <p>Sends go through a decorating session: {@code WebSocketSession} is not safe for concurrent use,
 * and a heartbeat racing a command dispatch would otherwise corrupt the stream.
 *
 * <p>The answer families live in {@link AgentSessionDockerFamilies} and {@link AgentSessionFamilies}, and the
 * awaiting-command/transfer state in {@link AgentSessionSupport}; this class owns the transport, the handshake
 * state and the lifecycle, and its public API is unchanged - the family methods are inherited rather than
 * redeclared.
 */
public final class AgentSession extends AgentSessionSupport {

    /**
     * How long one frame may sit in the delegate's send queue before the decorator gives up on the
     * session. Kept separate from the buffer budget because they answer different questions: this one is
     * about a stalled peer, that one about how much we are willing to hold for it.
     */
    private static final int SEND_TIME_LIMIT_MILLIS = 5_000;

    /**
     * Bytes the decorator may hold while a send is already in progress.
     *
     * <p>Deliberately not {@link FrameCodec#MAX_FRAME_CHARS}, which caps one inbound frame: sharing it
     * made the budget exactly one maximal frame, so the second queued frame pushed the buffer over the
     * limit and the decorator terminated the session as unreliable — a dropped connection in the field,
     * not a queue that was too tight. Sized for the transfer window: four unacknowledged chunks plus one.
     */
    private static final int SEND_BUFFER_BYTES = 5 * FrameCodec.MAX_FRAME_CHARS;

    private final FrameCodec codec;
    private final String sessionId;
    private final AgentRecord agent;
    private final WebSocketSession transport;
    /** The last host sample this session sent; null until the agent's first NODE_METRICS frame. */
    private volatile NodeMetrics latestMetrics;

    private final AtomicLong seq = new AtomicLong();
    private volatile OpaqueBytes outstandingNonce;
    private final AtomicReference<State> state = new AtomicReference<>(State.PENDING);
    private volatile String helloVersion;
    private volatile Route route;

    /**
     * When this side of the handshake began. A session that never answers its challenge must not be able to
     * squat a connection slot forever, and this is the only clock the sweep has: the agent is trusted with
     * the signature, not with remembering to close.
     */
    private final Instant createdAt = Instant.now();

    public AgentSession(FrameCodec codec, String sessionId, AgentRecord agent, WebSocketSession transport) {
        super(agent);
        this.codec = codec;
        this.sessionId = sessionId;
        this.agent = agent;
        this.transport = new ConcurrentWebSocketSessionDecorator(transport, SEND_TIME_LIMIT_MILLIS, SEND_BUFFER_BYTES);
    }

    public String sessionId() {
        return sessionId;
    }

    /** One sample, replacing the previous one; a sample is a fact about now, not history. */
    public void recordMetrics(NodeMetrics metrics) {
        this.latestMetrics = Objects.requireNonNull(metrics, "metrics");
    }

    public NodeMetrics latestMetrics() {
        return latestMetrics;
    }

    public AgentRecord agent() {
        return agent;
    }

    public boolean isAuthenticated() {
        return state.get() == State.ACTIVE;
    }

    /** When the handshake started, for the sweep that retires sessions which never answer. */
    Instant createdAt() {
        return createdAt;
    }

    public void markAuthenticated() {
        if (!tryActivate()) {
            throw new IllegalStateException("agent session is already closed");
        }
    }

    boolean tryActivate() {
        return state.compareAndSet(State.PENDING, State.ACTIVE);
    }

    void route(Route route) {
        this.route = route;
    }

    Route route() {
        return route;
    }

    void declareVersion(String version) {
        this.helloVersion = version;
    }

    String helloVersion() {
        return helloVersion;
    }

    enum State {
        PENDING,
        ACTIVE,
        CLOSING,
        CLOSED
    }

    @Override
    void refuseIfNotActive(String message) {
        if (state.get() != State.ACTIVE) {
            throw new AgentUnreachableException(message);
        }
    }

    OpaqueBytes challengeWith(OpaqueBytes nonce) {
        outstandingNonce = nonce;
        return nonce;
    }

    OpaqueBytes takeOutstandingNonce() {
        OpaqueBytes nonce = outstandingNonce;
        outstandingNonce = null;
        return nonce;
    }

    public void send(MsgType type, Object body) {
        String frame = codec.encode(ProtocolVersion.CURRENT, type, seq.incrementAndGet(), Instant.now(), body);
        try {
            transport.sendMessage(new TextMessage(frame));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write to agent " + agent.name(), e);
        }
    }

    void sendError(ErrorCode code, String message) {
        try {
            send(MsgType.ERROR, new ErrorFrame(code, message, null));
        } catch (InvalidFrameException | UncheckedIOException bestEffortFailure) {
            // Nothing left to report to; the caller closes the transport.

            System.getLogger(AgentSession.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * Sends the abort without touching the parked future: the answer to this command is still the agent's
     * {@code CommandResult}, and it arrives on the normal path with a null exit code. Completing the future here
     * would invent an outcome the machine has not reported yet.
     */
    void sendAbort(String commandId, String reason) {
        sendAbort(commandId, reason, commandId, commandId, 1, commandId, false);
    }

    void sendAbort(
            String commandId,
            String reason,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {
        send(
                MsgType.COMMAND_ABORT,
                new CommandAbort(commandId, reason, runId, stageRunId, attempt, ackToken, ackRequired));
        markAborted(commandId);
    }

    /** One answered Swarm listing: the resource says how to read {@code items}, the id says who asked. */
    public record SwarmListAnswer(String requestId, SwarmResource resource, List<?> items, boolean truncated) {

        public SwarmListAnswer(String requestId, SwarmResource resource, List<?> items) {
            this(requestId, resource, items, false);
        }

        public SwarmListAnswer {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(resource, "resource");
            items = List.copyOf(items);
        }
    }

    /** One answered listing: the resource says how to read {@code items}, the id says who asked. */
    public record DockerListAnswer(String requestId, DockerResource resource, List<?> items, boolean truncated) {

        public DockerListAnswer(String requestId, DockerResource resource, List<?> items) {
            this(requestId, resource, items, false);
        }

        public DockerListAnswer {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(resource, "resource");
            items = List.copyOf(items);
        }
    }

    /**
     * Not a frame from the peer: a note to whoever is driving this transfer that the session ended.
     */
    public record SessionGone(String transferId) implements TransferFrame {}

    public void shutdown() {
        if (!state.compareAndSet(State.PENDING, State.CLOSING) && !state.compareAndSet(State.ACTIVE, State.CLOSING)) {
            return;
        }
        abandonCommands();
        abandonTransfers();
        abandonDocker();
        abandonServices();
        state.set(State.CLOSED);
    }

    void closeQuietly() {
        shutdown();
        try {
            transport.close();
        } catch (IOException bestEffortFailure) {
            // Already gone.

            System.getLogger(AgentSession.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * Closes with a status that says why, so the agent's own log records a revocation rather than a
     * dropped socket it will try to retry through.
     */
    void closeForPolicyReason(String reason) {
        shutdown();
        try {
            transport.close(CloseStatus.POLICY_VIOLATION.withReason(reason));
        } catch (IOException | IllegalArgumentException e) {
            closeQuietly();
        }
    }
}
