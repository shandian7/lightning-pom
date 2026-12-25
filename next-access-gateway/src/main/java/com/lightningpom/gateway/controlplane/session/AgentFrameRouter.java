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
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.InvalidFrameException;
import com.lightningpom.session.UnknownFrameTypeException;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/** Decodes agent frames, routes them to their handler and rejects what a runner may not speak. */
final class AgentFrameRouter {

    private final AgentSessionHandler handler;
    private final AgentSessionLifecycle lifecycle;
    private final AgentHandshakeDriver handshake;
    private final AgentHeartbeatDriver heartbeatDriver;

    AgentFrameRouter(
            AgentSessionHandler handler,
            AgentSessionLifecycle lifecycle,
            AgentHandshakeDriver handshake,
            AgentHeartbeatDriver heartbeatDriver) {
        this.handler = handler;
        this.lifecycle = lifecycle;
        this.handshake = handshake;
        this.heartbeatDriver = heartbeatDriver;
    }

    void handle(WebSocketSession transport, TextMessage message) {
        DecodedFrame frame = decodeOrReject(transport, message);
        if (frame == null) {
            return;
        }
        try {
            if (rejectsRunnerFrame(transport, frame)) {
                return;
            }
            dispatch(transport, frame);
        } catch (InvalidFrameException malformedBody) {
            // The envelope was readable, but one reply body could not become its record. That is a frame
            // problem, not a session problem: drop this frame and keep the handshake and every in-flight
            // conversation. A malformed COMMAND_RESULT must not abort the machine's other commands, builds
            // and transfers.
            handler.metrics.frameIgnored("malformed-body");
            AgentSession session = handler.byTransport.get(transport);
            String peer = session == null
                    ? "an unauthenticated transport"
                    : "agent " + session.agent().id();
            handler.LOG.log(
                    System.Logger.Level.WARNING,
                    "dropping a malformed " + frame.type() + " frame from " + peer + ": " + malformedBody.getMessage(),
                    malformedBody);
        }
    }

    /** Decodes the envelope, ignoring an unknown append-only type and rejecting a malformed envelope. */
    private DecodedFrame decodeOrReject(WebSocketSession transport, TextMessage message) {
        try {
            return handler.codec.decode(message.getPayload());
        } catch (UnknownFrameTypeException unknown) {
            // Append-only: the peer speaks a newer protocol or a later slice, and this build has no branch
            // for the code. Skipping one frame is the contract; closing the socket would take every command,
            // build, transfer and terminal session on the machine down with it.
            handler.metrics.frameIgnored("unknown-type");
            handler.LOG.log(
                    System.Logger.Level.DEBUG,
                    () -> "ignoring a frame of unknown message type " + unknown.code() + " from an agent transport");
            return null;
        } catch (InvalidFrameException malformedEnvelope) {
            // The envelope itself is unusable: no type, no sequence, no version. There is nothing to skip
            // and nothing to correlate, so this stays the protocol violation that answers ERROR and closes.
            lifecycle.reject(transport, ErrorCode.INVALID_REQUEST, malformedEnvelope.getMessage());
            return null;
        }
    }

    /**
     * Refuses a runner frame outside the runner's conversations.
     *
     * <p>A build runner shares the handshake and speaks two conversations: its heartbeat, and the build
     * session's answers. Every other frame type is an agent answering a request only an agent was
     * sent, so a runner sending one is either a bug in the runner or somebody probing with a runner's identity
     * - both answer as unsupported.
     */
    private boolean rejectsRunnerFrame(WebSocketSession transport, DecodedFrame frame) {
        AgentSession known = handler.byTransport.get(transport);
        if (known != null
                && known.isAuthenticated()
                && known.agent().kind() == SubjectKind.RUNNER
                && !runnerMaySpeak(frame.type())) {
            lifecycle.rejectSession(
                    known,
                    ErrorCode.NOT_SUPPORTED,
                    "a build runner speaks the handshake, the heartbeat, its build answers and its file"
                            + " replies only");
            return true;
        }
        return false;
    }

    private void dispatch(WebSocketSession transport, DecodedFrame frame) {
        switch (frame.type()) {
            case HELLO -> handshake.hello(transport, frame);
            case CHALLENGE_ANSWER -> handshake.answer(transport, frame);
            case HEARTBEAT -> heartbeatDriver.heartbeat(transport, frame);
            case NODE_METRICS -> nodeMetrics(transport, frame);
            case COMMAND_RESULT -> handler.replies.result(transport, frame);
            case COMMAND_REFUSED -> handler.replies.refused(transport, frame);
            case COMMAND_OUTPUT -> handler.replies.output(transport, frame);
            case DOCKER_CONTAINERS_RESULT, DOCKER_IMAGES_RESULT, DOCKER_NETWORKS_RESULT, DOCKER_VOLUMES_RESULT ->
                handler.replies.dockerResult(transport, frame);
            case SWARM_NODES_RESULT, SWARM_SERVICES_RESULT, SWARM_TASKS_RESULT ->
                handler.replies.swarmResult(transport, frame);
            case SWARM_SERVICE_ACTION_RESULT -> handler.replies.swarmActionResult(transport, frame);
            case SWARM_SERVICE_UPSERT_RESULT -> handler.replies.swarmUpsertResult(transport, frame);
            case DOCKER_ACTION_RESULT -> handler.replies.dockerAction(transport, frame);
            case DOCKER_PULL_PROGRESS -> handler.replies.dockerPullProgress(transport, frame);
            case DOCKER_PULL_RESULT -> handler.replies.dockerPullResult(transport, frame);
            case DOCKER_IMAGE_REMOVE_RESULT -> handler.replies.dockerImageRemoveResult(transport, frame);
            case DOCKER_LOG_CHUNK, SWARM_LOG_CHUNK -> handler.replies.dockerLogChunk(transport, frame);
            case DOCKER_LOG_CLOSE, SWARM_LOG_CLOSE -> handler.replies.dockerLogClose(transport, frame);
            case DOCKER_EXEC_OUTPUT -> handler.replies.dockerExecOutput(transport, frame);
            case DOCKER_EXEC_EXIT -> handler.replies.dockerExecExit(transport, frame);
            case BUILD_LOG_CHUNK -> handler.replies.buildLogChunk(transport, frame);
            case BUILD_END -> handler.replies.buildEnd(transport, frame);
            case STAGE_EXIT_ACK -> stageExitAck(transport, frame);
            case STAGE_ACTIVITY -> stageActivity(transport, frame);
            case SVN_INFO_RESULT -> handler.replies.svnInfoResult(transport, frame);
            case SERVICE_DEFINITION_ACK, SERVICE_ACTION_RESULT, SERVICE_LOG_RESULT, SERVICE_RUNTIME ->
                handler.replies.serviceReply(transport, frame);
            case FILE_MANAGE_RESULT -> handler.replies.fileManageReply(transport, frame);
            case FILE_WRITE_RESULT -> handler.replies.fileWriteReply(transport, frame);
            case AGENT_UPGRADE_OFFER_ACK -> handler.replies.upgradeOfferReply(transport, frame);
            case AGENT_UPGRADE_APPLY_ACK -> handler.replies.upgradeApplyReply(transport, frame);
            case AGENT_UPGRADE_REPORT -> handler.replies.upgradeReportReply(transport, frame);
            case AGENT_UPGRADE_PROGRESS -> handler.replies.upgradeProgressReply(transport, frame);
            case DOCKER_FAILED -> handler.replies.dockerFailed(transport, frame);
            case FILE_OPEN_ACK,
                    FILE_ACK,
                    FILE_FINISHED,
                    FILE_CHUNK,
                    FILE_CLOSE,
                    FILE_PULL_AVAILABLE,
                    FILE_CANCEL,
                    FILE_DELETE_RESULT -> handler.replies.transferReply(transport, frame);
            case ERROR -> handler.replies.error(transport, frame);
            default ->
                lifecycle.reject(
                        transport,
                        ErrorCode.INVALID_REQUEST,
                        "control plane does not accept " + frame.type() + " on this endpoint");
        }
    }

    private void stageExitAck(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            lifecycle.reject(transport, ErrorCode.UNAUTHORIZED, "stage exit ack before authentication");
            return;
        }
        StageExitAck ack = handler.codec.body(frame, StageExitAck.class);
        for (BiConsumer<AgentRecord, StageExitAck> consumer : handler.stageExitAcks) {
            consumer.accept(session.agent(), ack);
        }
    }

    /**
     * One machine's report of what it is still executing.
     *
     * <p>The answer is mandatory even when no domain listens: the runner needs to know the platform read the
     * report, and an empty report acknowledged as {@code idle} is the only statement that a later silence can
     * be measured against. A listener that fails answers with the neutral acknowledgement rather than closing
     * a healthy session - a reconciliation bug must not look like a protocol violation.
     */
    private void stageActivity(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            lifecycle.reject(transport, ErrorCode.UNAUTHORIZED, "stage activity arrives only after the handshake");
            return;
        }
        StageActivity activity = handler.codec.body(frame, StageActivity.class);
        StageActivityAck ack = new StageActivityAck(
                activity.activityId(),
                activity.stages().size(),
                0,
                activity.stages().isEmpty(),
                List.of());
        for (BiFunction<AgentRecord, StageActivity, StageActivityAck> listener : handler.stageActivities) {
            try {
                ack = listener.apply(session.agent(), activity);
            } catch (RuntimeException e) {
                handler.LOG.log(
                        System.Logger.Level.WARNING,
                        "stage activity reconciliation failed for agent "
                                + session.agent().id(),
                        e);
            }
        }
        try {
            session.send(MsgType.STAGE_ACTIVITY_ACK, ack);
        } catch (RuntimeException e) {
            // The socket is on its way out; the next beat repeats the same facts.
            handler.LOG.log(System.Logger.Level.DEBUG, "could not acknowledge a stage activity report", e);
        }
    }

    private void nodeMetrics(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            lifecycle.reject(transport, ErrorCode.UNAUTHORIZED, "node metrics arrive only after the handshake");
            return;
        }
        NodeMetrics sample = handler.codec.body(frame, NodeMetrics.class);
        session.recordMetrics(sample);
        // A sample that cannot be kept is a missing point on a chart, not a reason to drop a healthy
        // session: the live read has already been updated, and the next sample arrives in 30 seconds.
        try {
            handler.metricHistory.appendSample(
                    session.agent().tenant(), session.agent().id(), sample);
        } catch (RuntimeException notKept) {
            handler.LOG.log(
                    System.Logger.Level.WARNING,
                    "metric sample from agent " + session.agent().id() + " was not stored",
                    notKept);
        }
    }

    /**
     * The frames a build runner may speak: its heartbeat, the build session's answers, and the replies of
     * the file roots it serves. A release pulling an artifact is answered with exactly those file frames, so
     * leaving them out of this set closed the session in the middle of the pull and failed the stage as
     * {@code ARTIFACT_UNAVAILABLE}. Request frames ({@code FILE_PULL_REQUEST}, {@code FILE_OPEN}, ...) stay
     * agent-side: a runner never dials one.
     */
    private static boolean runnerMaySpeak(MsgType type) {
        return switch (type) {
            case HEARTBEAT,
                    BUILD_LOG_CHUNK,
                    BUILD_END,
                    STAGE_EXIT_ACK,
                    STAGE_ACTIVITY,
                    SVN_INFO_RESULT,
                    FILE_PULL_AVAILABLE,
                    FILE_CHUNK,
                    FILE_CLOSE,
                    FILE_FINISHED,
                    FILE_MANAGE_RESULT,
                    FILE_WRITE_RESULT,
                    FILE_DELETE_RESULT -> true;
            default -> false;
        };
    }
}
