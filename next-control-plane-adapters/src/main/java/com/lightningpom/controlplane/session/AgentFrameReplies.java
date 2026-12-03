package com.lightningpom.controlplane.session;

import com.lightningpom.controlplane.logging.LogLabels;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandRefused;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerFailure;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.DockerResource;
import com.lightningpom.protocol.DockerVolumesResult;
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
import com.lightningpom.protocol.SvnInfoResult;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmResource;
import com.lightningpom.protocol.SwarmServiceActionResult;
import com.lightningpom.protocol.SwarmServiceUpsertResult;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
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

    private final AgentSessionHandler handler;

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

    /**
     * Routes one service-action acceptance to the waiter its request id names. An id this instance never staged
     * is dropped by the session, for the same reason a listing answer with a foreign id is.
     */
    void swarmActionResult(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a swarm action answer before authentication",
                SwarmServiceActionResult.class,
                AgentSession::deliverSwarmAction);
    }

    void swarmUpsertResult(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a swarm upsert answer before authentication",
                SwarmServiceUpsertResult.class,
                AgentSession::deliverSwarmUpsert);
    }

    /**
     * The engine was asked and did not answer. Bounded before it becomes an HTTP body: the agent is trusted
     * to be our agent, but a sentence that travels to a browser still needs a ceiling.
     */
    void dockerAction(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a docker action answer before authentication",
                DockerActionResult.class,
                AgentSession::deliverDockerAction);
    }

    /** Progress is advisory, so it is delivered to whichever sink is still waiting and never answered. */
    void dockerPullProgress(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "docker progress before authentication",
                DockerPullProgress.class,
                AgentSession::deliverDockerPullProgress);
    }

    void dockerPullResult(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a docker pull answer before authentication",
                DockerPullResult.class,
                AgentSession::deliverDockerPull);
    }

    void dockerImageRemoveResult(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a docker image answer before authentication",
                DockerImageRemoveResult.class,
                AgentSession::deliverDockerImageRemove);
    }

    /**
     * One log chunk. The body is validated by its record, so a malformed chunk is refused with the session's
     * usual ERROR, and a chunk for a stream this instance never staged is dropped by the session.
     */
    void buildLogChunk(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a build log chunk before authentication",
                BuildLogChunk.class,
                AgentSession::deliverBuildChunk);
    }

    void buildEnd(WebSocketSession transport, DecodedFrame frame) {
        reply(transport, frame, "a build end before authentication", BuildEnd.class, AgentSession::deliverBuildEnd);
    }

    void svnInfoResult(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "an svn info answer before authentication",
                SvnInfoResult.class,
                AgentSession::deliverSvnInfo);
    }

    void dockerLogChunk(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a docker log chunk before authentication",
                DockerLogChunk.class,
                AgentSession::deliverDockerLogChunk);
    }

    void dockerLogClose(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a docker log close before authentication",
                DockerLogClose.class,
                AgentSession::deliverDockerLogClose);
    }

    /**
     * One slice of an exec process's output. The body is validated by its record, so a malformed frame is
     * refused with the session's usual ERROR, and an output for a session this instance never staged is
     * dropped by the session.
     */
    void dockerExecOutput(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a docker exec output before authentication",
                DockerExecOutput.class,
                AgentSession::deliverDockerExecOutput);
    }

    /** The one frame that ends an exec session; the waiter is removed before its listener hears the code. */
    void dockerExecExit(WebSocketSession transport, DecodedFrame frame) {
        reply(
                transport,
                frame,
                "a docker exec exit before authentication",
                DockerExecExit.class,
                AgentSession::deliverDockerExecExit);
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
     * M14-1 defines the service frames and the agent's answers; the durable runtime mirror and its API arrive in
     * M14-3. Reading the three answers here is still required: a frame that only one end knows how to decode is
     * a one-way wire, and the discriminator inventory refuses it before M14-3 can add the consumer.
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

    /**
     * Routes one listing answer to the waiter its request id names.
     *
     * <p>The four payloads keep their own types on the wire; they are folded into one answer only here, where
     * the resource is known from the frame type. An id this instance never staged is dropped: another instance
     * may have asked, and guessing would hand one operator another's list.
     */
    void dockerResult(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.UNAUTHORIZED, "a docker answer before authentication");
            return;
        }
        AgentSession.DockerListAnswer answer = switch (frame.type()) {
            case DOCKER_CONTAINERS_RESULT -> {
                DockerContainersResult result = handler.codec.body(frame, DockerContainersResult.class);
                yield new AgentSession.DockerListAnswer(
                        result.requestId(), DockerResource.CONTAINERS, result.containers(), result.truncated());
            }
            case DOCKER_IMAGES_RESULT -> {
                DockerImagesResult result = handler.codec.body(frame, DockerImagesResult.class);
                yield new AgentSession.DockerListAnswer(
                        result.requestId(), DockerResource.IMAGES, result.images(), result.truncated());
            }
            case DOCKER_NETWORKS_RESULT -> {
                DockerNetworksResult result = handler.codec.body(frame, DockerNetworksResult.class);
                yield new AgentSession.DockerListAnswer(
                        result.requestId(), DockerResource.NETWORKS, result.networks(), result.truncated());
            }
            case DOCKER_VOLUMES_RESULT -> {
                DockerVolumesResult result = handler.codec.body(frame, DockerVolumesResult.class);
                yield new AgentSession.DockerListAnswer(
                        result.requestId(), DockerResource.VOLUMES, result.volumes(), result.truncated());
            }
            default -> throw new IllegalArgumentException(frame.type() + " is not a docker result");
        };
        session.deliverDocker(answer);
    }

    /**
     * Routes one Swarm listing answer to the waiter its request id names.
     *
     * <p>The three payloads keep their own types on the wire; they are folded into one answer only here,
     * where the resource is known from the frame type. An id this instance never staged is dropped: another
     * instance may have asked, and guessing would hand one operator another's cluster.
     */
    void swarmResult(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.UNAUTHORIZED, "a swarm answer before authentication");
            return;
        }
        AgentSession.SwarmListAnswer answer = switch (frame.type()) {
            case SWARM_NODES_RESULT -> {
                SwarmNodesResult result = handler.codec.body(frame, SwarmNodesResult.class);
                yield new AgentSession.SwarmListAnswer(
                        result.requestId(), SwarmResource.NODES, result.nodes(), result.truncated());
            }
            case SWARM_SERVICES_RESULT -> {
                SwarmServicesResult result = handler.codec.body(frame, SwarmServicesResult.class);
                yield new AgentSession.SwarmListAnswer(
                        result.requestId(), SwarmResource.SERVICES, result.services(), result.truncated());
            }
            case SWARM_TASKS_RESULT -> {
                SwarmTasksResult result = handler.codec.body(frame, SwarmTasksResult.class);
                yield new AgentSession.SwarmListAnswer(
                        result.requestId(), SwarmResource.TASKS, result.tasks(), result.truncated());
            }
            default -> throw new IllegalArgumentException(frame.type() + " is not a swarm result");
        };
        session.deliverSwarm(answer);
    }

    void dockerFailed(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            handler.reject(transport, ErrorCode.UNAUTHORIZED, "a docker failure before authentication");
            return;
        }
        DockerFailure failure = handler.codec.body(frame, DockerFailure.class);
        String reason = failure.reason();
        if (reason.length() > 200) {
            reason = reason.substring(0, 200);
        }
        session.failDocker(failure.requestId(), reason);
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
