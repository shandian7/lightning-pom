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

import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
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
import com.lightningpom.protocol.SvnInfoResult;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmResource;
import com.lightningpom.protocol.SwarmServiceActionResult;
import com.lightningpom.protocol.SwarmServiceUpsertResult;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import com.lightningpom.session.DecodedFrame;
import org.springframework.web.socket.WebSocketSession;

/** Docker, swarm, build and svn replies routed through the shared reply template. */
final class AgentReplyRoutes {

    private final AgentFrameReplies host;

    AgentReplyRoutes(AgentFrameReplies host) {
        this.host = host;
    }

    /**
     * Routes one service-action acceptance to the waiter its request id names. An id this instance never staged
     * is dropped by the session, for the same reason a listing answer with a foreign id is.
     */
    void swarmActionResult(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
                transport,
                frame,
                "a swarm action answer before authentication",
                SwarmServiceActionResult.class,
                AgentSession::deliverSwarmAction);
    }

    void swarmUpsertResult(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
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
        host.reply(
                transport,
                frame,
                "a docker action answer before authentication",
                DockerActionResult.class,
                AgentSession::deliverDockerAction);
    }

    void dockerPullProgress(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
                transport,
                frame,
                "docker progress before authentication",
                DockerPullProgress.class,
                AgentSession::deliverDockerPullProgress);
    }

    void dockerPullResult(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
                transport,
                frame,
                "a docker pull answer before authentication",
                DockerPullResult.class,
                AgentSession::deliverDockerPull);
    }

    void dockerImageRemoveResult(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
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
        host.reply(
                transport,
                frame,
                "a build log chunk before authentication",
                BuildLogChunk.class,
                AgentSession::deliverBuildChunk);
    }

    void buildEnd(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
                transport, frame, "a build end before authentication", BuildEnd.class, AgentSession::deliverBuildEnd);
    }

    void svnInfoResult(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
                transport,
                frame,
                "an svn info answer before authentication",
                SvnInfoResult.class,
                AgentSession::deliverSvnInfo);
    }

    void dockerLogChunk(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
                transport,
                frame,
                "a docker log chunk before authentication",
                DockerLogChunk.class,
                AgentSession::deliverDockerLogChunk);
    }

    void dockerLogClose(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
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
        host.reply(
                transport,
                frame,
                "a docker exec output before authentication",
                DockerExecOutput.class,
                AgentSession::deliverDockerExecOutput);
    }

    void dockerExecExit(WebSocketSession transport, DecodedFrame frame) {
        host.reply(
                transport,
                frame,
                "a docker exec exit before authentication",
                DockerExecExit.class,
                AgentSession::deliverDockerExecExit);
    }

    /**
     * Routes one listing answer to the waiter its request id names.
     *
     * <p>The four payloads keep their own types on the wire; they are folded into one answer only here, where
     * the resource is known from the frame type. An id this instance never staged is dropped: another instance
     * may have asked, and guessing would hand one operator another's list.
     */
    void dockerResult(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = host.handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            host.handler.reject(transport, ErrorCode.UNAUTHORIZED, "a docker answer before authentication");
            return;
        }
        AgentSession.DockerListAnswer answer = switch (frame.type()) {
            case DOCKER_CONTAINERS_RESULT -> {
                DockerContainersResult result = host.handler.codec.body(frame, DockerContainersResult.class);
                yield new AgentSession.DockerListAnswer(
                        result.requestId(), DockerResource.CONTAINERS, result.containers(), result.truncated());
            }
            case DOCKER_IMAGES_RESULT -> {
                DockerImagesResult result = host.handler.codec.body(frame, DockerImagesResult.class);
                yield new AgentSession.DockerListAnswer(
                        result.requestId(), DockerResource.IMAGES, result.images(), result.truncated());
            }
            case DOCKER_NETWORKS_RESULT -> {
                DockerNetworksResult result = host.handler.codec.body(frame, DockerNetworksResult.class);
                yield new AgentSession.DockerListAnswer(
                        result.requestId(), DockerResource.NETWORKS, result.networks(), result.truncated());
            }
            case DOCKER_VOLUMES_RESULT -> {
                DockerVolumesResult result = host.handler.codec.body(frame, DockerVolumesResult.class);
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
        AgentSession session = host.handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            host.handler.reject(transport, ErrorCode.UNAUTHORIZED, "a swarm answer before authentication");
            return;
        }
        AgentSession.SwarmListAnswer answer = switch (frame.type()) {
            case SWARM_NODES_RESULT -> {
                SwarmNodesResult result = host.handler.codec.body(frame, SwarmNodesResult.class);
                yield new AgentSession.SwarmListAnswer(
                        result.requestId(), SwarmResource.NODES, result.nodes(), result.truncated());
            }
            case SWARM_SERVICES_RESULT -> {
                SwarmServicesResult result = host.handler.codec.body(frame, SwarmServicesResult.class);
                yield new AgentSession.SwarmListAnswer(
                        result.requestId(), SwarmResource.SERVICES, result.services(), result.truncated());
            }
            case SWARM_TASKS_RESULT -> {
                SwarmTasksResult result = host.handler.codec.body(frame, SwarmTasksResult.class);
                yield new AgentSession.SwarmListAnswer(
                        result.requestId(), SwarmResource.TASKS, result.tasks(), result.truncated());
            }
            default -> throw new IllegalArgumentException(frame.type() + " is not a swarm result");
        };
        session.deliverSwarm(answer);
    }

    void dockerFailed(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = host.handler.byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            host.handler.reject(transport, ErrorCode.UNAUTHORIZED, "a docker failure before authentication");
            return;
        }
        DockerFailure failure = host.handler.codec.body(frame, DockerFailure.class);
        String reason = failure.reason();
        if (reason.length() > 200) {
            reason = reason.substring(0, 200);
        }
        session.failDocker(failure.requestId(), reason);
    }
}
