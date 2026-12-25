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

import com.lightningpom.platform.controlplane.logging.LogLabels;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandRefused;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileDeleteResult;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FileManageResult;
import com.lightningpom.protocol.FileOpenAck;
import com.lightningpom.protocol.FilePullAvailable;
import com.lightningpom.protocol.FileWriteResult;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ServiceActionResult;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceLogResult;
import com.lightningpom.protocol.ServiceRuntimeReport;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.DecodedFrame;
import java.util.function.BiConsumer;
import org.springframework.web.socket.WebSocketSession;

/**
 * The answers an agent sends back, as opposed to the handshake and the pump that carry them.
 *
 * <p>Every reply is the same three steps - find the session, refuse an answer that arrived before the
 * handshake, hand the decoded body to whoever waits for it - so that shape is written once here and each
 * frame names only its refusal, its body type and its waiter. The handler keeps the transport table, the
 * codec and the refusal path; this reads them through the handler it was built with.
 */
final class AgentFrameReplies {

    final AgentSessionHandler handler;
    private final AgentReplyRoutes routes = new AgentReplyRoutes(this);

    AgentFrameReplies(AgentSessionHandler handler) {
        this.handler = handler;
    }

    /**
     * One answer from an authenticated session: find the session, refuse an answer that arrives before the
     * handshake, and hand the decoded body to whoever is waiting for it. Every reply frame is this same shape,
     * so the shape lives here once and each frame names only its refusal, its body type and its waiter.
     */
    <T> void reply(
            WebSocketSession transport,
            DecodedFrame frame,
            String refusal,
            Class<T> body,
            BiConsumer<AgentSession, T> deliver) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.UNAUTHORIZED, refusal);
            return;
        }
        deliver.accept(session, handler.codec.body(frame, body));
    }

    void fileManageReply(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a file browse reply before authentication",
                FileManageResult.class,
                AgentSession::completeFileManage);
    }

    void upgradeOfferReply(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "an upgrade offer reply before authentication",
                AgentUpgradeOfferAck.class,
                AgentSession::completeUpgradeOffer);
    }

    void upgradeApplyReply(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "an upgrade apply reply before authentication",
                AgentUpgradeApplyAck.class,
                AgentSession::completeUpgradeApply);
    }

    void fileWriteReply(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a file write reply before authentication",
                FileWriteResult.class,
                AgentSession::completeFileWrite);
    }

    void output(WebSocketSession transport, DecodedFrame frame) {
        reply(transport, frame, "command output before authentication", CommandOutput.class, AgentSession::deliver);
    }

    void result(WebSocketSession transport, DecodedFrame frame) {
        reply(transport, frame, "result before authentication", CommandResult.class, AgentSession::deliver);
    }

    /**
     * Routes the machine's refusal to the command it is waiting for.
     *
     * <p>A refusal is a terminal state, so the waiting command is answered with one rather than left to run
     * out its deadline: the difference between "this machine refused it" and "this machine went quiet" is the
     * difference between a policy the operator can act on and a transport they have to chase.
     */
    void refused(WebSocketSession transport, DecodedFrame frame) {
        reply(transport, frame, "refusal before authentication", CommandRefused.class, AgentSession::deliverRefusal);
    }

    void swarmActionResult(WebSocketSession transport, DecodedFrame frame) {
        routes.swarmActionResult(transport, frame);
    }

    void swarmUpsertResult(WebSocketSession transport, DecodedFrame frame) {
        routes.swarmUpsertResult(transport, frame);
    }

    void dockerAction(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerAction(transport, frame);
    }

    /** Progress is advisory, so it is delivered to whichever sink is still waiting and never answered. */
    void dockerPullProgress(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerPullProgress(transport, frame);
    }

    void dockerPullResult(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerPullResult(transport, frame);
    }

    void dockerImageRemoveResult(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerImageRemoveResult(transport, frame);
    }

    void buildLogChunk(WebSocketSession transport, DecodedFrame frame) {
        routes.buildLogChunk(transport, frame);
    }

    void buildEnd(WebSocketSession transport, DecodedFrame frame) {
        routes.buildEnd(transport, frame);
    }

    void svnInfoResult(WebSocketSession transport, DecodedFrame frame) {
        routes.svnInfoResult(transport, frame);
    }

    void dockerLogChunk(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerLogChunk(transport, frame);
    }

    void dockerLogClose(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerLogClose(transport, frame);
    }

    void dockerExecOutput(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerExecOutput(transport, frame);
    }

    /** The one frame that ends an exec session; the waiter is removed before its listener hears the code. */
    void dockerExecExit(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerExecExit(transport, frame);
    }

    /**
     * An ERROR frame is the agent's refusal of ONE thing this instance asked for, not a request and not a
     * protocol violation. The common case is a benign race: an abort overtakes a command's own result,
     * the agent answers NOT_FOUND, and nothing of value was lost. Refusing ERROR here - which is what the
     * default branch did - answered with another ERROR and closed the whole session, so a bookkeeping
     * race took down every transfer, command and terminal session on that machine at once.
     *
     * <p>There is no waiter to wake: the frame carries a protocol code and, optionally, a related command id,
     * and inventing a result for a command whose outcome the machine has not reported would be a lie. What the
     * operator needs is one log line; what the fleet needs is the session staying up.
     */
    void error(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.INVALID_REQUEST, "an error frame before authentication");
            return;
        }
        ErrorFrame body = handler.codec.body(frame, ErrorFrame.class);
        System.getLogger(AgentSessionHandler.class.getName())
                .log(
                        System.Logger.Level.WARNING,
                        "agent "
                                + LogLabels.safe(session.agent().name())
                                + " refused one frame: code=" + body.code()
                                + " related="
                                + LogLabels.safe(body.relatedCommandId())
                                + " reason="
                                + LogLabels.safe(body.message()));
    }

    void upgradeReportReply(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.UNAUTHORIZED, "an upgrade report before authentication");
            return;
        }
        AgentUpgradeReport report = handler.codec.body(frame, AgentUpgradeReport.class);
        session.completeUpgradeReport(report);
        handler.upgradeReports.report(session.agent(), report);
    }

    void upgradeProgressReply(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.UNAUTHORIZED, "upgrade progress before authentication");
            return;
        }
        AgentUpgradeProgress progress = handler.codec.body(frame, AgentUpgradeProgress.class);
        handler.upgradeReports.progress(session.agent(), progress);
    }

    void transferReply(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.UNAUTHORIZED, "a transfer reply before authentication");
            return;
        }
        // Every file frame names its transfer, so routing does not need a switch over the message table
        // that would have to be edited each time a frame is added.
        session.deliverTransfer((TransferFrame) handler.codec.body(frame, bodyTypeFor(frame.type())));
    }

    /**
     * The service frames and the agent's answers came first; the durable runtime mirror and its API came later.
     * Reading the three answers here is still required: a frame that only one end knows how to decode is a
     * one-way wire, and the discriminator inventory refuses it before that consumer can be added.
     */
    void serviceReply(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.UNAUTHORIZED, "service reply before authentication");
            return;
        }
        switch (frame.type()) {
            case SERVICE_DEFINITION_ACK ->
                session.deliverServiceDefinition(handler.codec.body(frame, ServiceDefinitionAck.class));
            case SERVICE_ACTION_RESULT ->
                session.deliverServiceAction(handler.codec.body(frame, ServiceActionResult.class));
            case SERVICE_LOG_RESULT -> session.deliverServiceLog(handler.codec.body(frame, ServiceLogResult.class));
            case SERVICE_RUNTIME ->
                handler.serviceListener.runtimeReport(
                        session.agent().tenant(), handler.codec.body(frame, ServiceRuntimeReport.class));
            default -> throw new IllegalArgumentException(frame.type() + " is not a service reply");
        }
    }

    void dockerResult(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerResult(transport, frame);
    }

    void swarmResult(WebSocketSession transport, DecodedFrame frame) {
        routes.swarmResult(transport, frame);
    }

    void dockerFailed(WebSocketSession transport, DecodedFrame frame) {
        routes.dockerFailed(transport, frame);
    }

    static Class<?> bodyTypeFor(MsgType type) {
        return switch (type) {
            case FILE_OPEN_ACK -> FileOpenAck.class;
            case FILE_ACK -> FileAck.class;
            case FILE_FINISHED -> FileFinished.class;
            case FILE_CHUNK -> FileChunk.class;
            case FILE_CLOSE -> FileClose.class;
            case FILE_PULL_AVAILABLE -> FilePullAvailable.class;
            case FILE_CANCEL -> FileCancel.class;
            case FILE_DELETE_RESULT -> FileDeleteResult.class;
            default -> throw new IllegalArgumentException(type + " is not a transfer reply");
        };
    }
}
