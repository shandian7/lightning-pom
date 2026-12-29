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

import com.lightningpom.session.DecodedFrame;
import org.springframework.web.socket.WebSocketSession;

/** Reply-frame dispatch table extracted from {@link AgentFrameRouter}; returns false for unmatched types. */
final class AgentReplyFrameRouter {

    private final AgentSessionHandler handler;

    AgentReplyFrameRouter(AgentSessionHandler handler) {
        this.handler = handler;
    }

    boolean dispatch(WebSocketSession transport, DecodedFrame frame) {
        return dispatchCommandAndSwarmReplies(transport, frame)
                || dispatchDockerActionReplies(transport, frame)
                || dispatchBuildAndServiceReplies(transport, frame)
                || dispatchFileAndUpgradeReplies(transport, frame)
                || dispatchTransferAndErrorReplies(transport, frame);
    }

    private boolean dispatchCommandAndSwarmReplies(WebSocketSession transport, DecodedFrame frame) {
        return switch (frame.type()) {
            case COMMAND_RESULT -> {
                handler.replies.result(transport, frame);
                yield true;
            }
            case COMMAND_REFUSED -> {
                handler.replies.refused(transport, frame);
                yield true;
            }
            case COMMAND_OUTPUT -> {
                handler.replies.output(transport, frame);
                yield true;
            }
            case DOCKER_CONTAINERS_RESULT, DOCKER_IMAGES_RESULT, DOCKER_NETWORKS_RESULT, DOCKER_VOLUMES_RESULT -> {
                handler.replies.dockerResult(transport, frame);
                yield true;
            }
            case SWARM_NODES_RESULT, SWARM_SERVICES_RESULT, SWARM_TASKS_RESULT -> {
                handler.replies.swarmResult(transport, frame);
                yield true;
            }
            default -> false;
        };
    }

    private boolean dispatchDockerActionReplies(WebSocketSession transport, DecodedFrame frame) {
        return switch (frame.type()) {
            case SWARM_SERVICE_ACTION_RESULT -> {
                handler.replies.swarmActionResult(transport, frame);
                yield true;
            }
            case SWARM_SERVICE_UPSERT_RESULT -> {
                handler.replies.swarmUpsertResult(transport, frame);
                yield true;
            }
            case DOCKER_ACTION_RESULT -> {
                handler.replies.dockerAction(transport, frame);
                yield true;
            }
            case DOCKER_PULL_PROGRESS -> {
                handler.replies.dockerPullProgress(transport, frame);
                yield true;
            }
            case DOCKER_PULL_RESULT -> {
                handler.replies.dockerPullResult(transport, frame);
                yield true;
            }
            case DOCKER_IMAGE_REMOVE_RESULT -> {
                handler.replies.dockerImageRemoveResult(transport, frame);
                yield true;
            }
            case DOCKER_LOG_CHUNK, SWARM_LOG_CHUNK -> {
                handler.replies.dockerLogChunk(transport, frame);
                yield true;
            }
            case DOCKER_LOG_CLOSE, SWARM_LOG_CLOSE -> {
                handler.replies.dockerLogClose(transport, frame);
                yield true;
            }
            case DOCKER_EXEC_OUTPUT -> {
                handler.replies.dockerExecOutput(transport, frame);
                yield true;
            }
            case DOCKER_EXEC_EXIT -> {
                handler.replies.dockerExecExit(transport, frame);
                yield true;
            }
            case DOCKER_FAILED -> {
                handler.replies.dockerFailed(transport, frame);
                yield true;
            }
            default -> false;
        };
    }

    private boolean dispatchBuildAndServiceReplies(WebSocketSession transport, DecodedFrame frame) {
        return switch (frame.type()) {
            case BUILD_LOG_CHUNK -> {
                handler.replies.buildLogChunk(transport, frame);
                yield true;
            }
            case BUILD_END -> {
                handler.replies.buildEnd(transport, frame);
                yield true;
            }
            case SVN_INFO_RESULT -> {
                handler.replies.svnInfoResult(transport, frame);
                yield true;
            }
            case SERVICE_DEFINITION_ACK, SERVICE_ACTION_RESULT, SERVICE_LOG_RESULT, SERVICE_RUNTIME -> {
                handler.replies.serviceReply(transport, frame);
                yield true;
            }
            default -> false;
        };
    }

    private boolean dispatchFileAndUpgradeReplies(WebSocketSession transport, DecodedFrame frame) {
        return switch (frame.type()) {
            case FILE_MANAGE_RESULT -> {
                handler.replies.fileManageReply(transport, frame);
                yield true;
            }
            case FILE_WRITE_RESULT -> {
                handler.replies.fileWriteReply(transport, frame);
                yield true;
            }
            case AGENT_UPGRADE_OFFER_ACK -> {
                handler.replies.upgradeOfferReply(transport, frame);
                yield true;
            }
            case AGENT_UPGRADE_APPLY_ACK -> {
                handler.replies.upgradeApplyReply(transport, frame);
                yield true;
            }
            case AGENT_UPGRADE_REPORT -> {
                handler.replies.upgradeReportReply(transport, frame);
                yield true;
            }
            case AGENT_UPGRADE_PROGRESS -> {
                handler.replies.upgradeProgressReply(transport, frame);
                yield true;
            }
            default -> false;
        };
    }

    private boolean dispatchTransferAndErrorReplies(WebSocketSession transport, DecodedFrame frame) {
        return switch (frame.type()) {
            case FILE_OPEN_ACK,
                    FILE_ACK,
                    FILE_FINISHED,
                    FILE_CHUNK,
                    FILE_CLOSE,
                    FILE_PULL_AVAILABLE,
                    FILE_CANCEL,
                    FILE_DELETE_RESULT -> {
                handler.replies.transferReply(transport, frame);
                yield true;
            }
            case ERROR -> {
                handler.replies.error(transport, frame);
                yield true;
            }
            default -> false;
        };
    }
}
