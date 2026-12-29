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
package com.lightningpom.agent.session;

import com.lightningpom.protocol.BuildCancel;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerListRequest;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.DockerPullCancel;
import com.lightningpom.protocol.DockerPullRequest;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceSnapshotFrame;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SwarmListRequest;
import com.lightningpom.protocol.SwarmLogOpen;
import com.lightningpom.protocol.SwarmServiceActionRequest;
import com.lightningpom.protocol.SwarmServiceUpsertRequest;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.util.concurrent.ExecutorService;

/**
 * Request-frame dispatch for the agent's docker, swarm, build and service workers, extracted from
 * {@link AgentFrameDispatcher}. Returns false for frame types owned elsewhere.
 */
final class AgentWorkerFrameRouter {

    private final FrameCodec codec;
    private final ExecutorService commands;
    private final AgentDockerWorker docker;
    private final AgentSwarmWorker swarm;
    private final AgentBuildWorker build;
    private final AgentServiceWorker services;

    AgentWorkerFrameRouter(
            FrameCodec codec,
            ExecutorService commands,
            AgentDockerWorker docker,
            AgentSwarmWorker swarm,
            AgentBuildWorker build,
            AgentServiceWorker services) {
        this.codec = codec;
        this.commands = commands;
        this.docker = docker;
        this.swarm = swarm;
        this.build = build;
        this.services = services;
    }

    boolean dispatch(DecodedFrame frame) {
        return handleDocker(frame) || handleSwarm(frame) || handleBuild(frame) || handleService(frame);
    }

    private boolean handleDocker(DecodedFrame frame) {
        return switch (frame.type()) {
            case DOCKER_ACTION_REQUEST -> {
                docker.action(codec.body(frame, DockerActionRequest.class));
                yield true;
            }
            case DOCKER_PULL_REQUEST -> {
                docker.pull(codec.body(frame, DockerPullRequest.class));
                yield true;
            }
            case DOCKER_PULL_CANCEL -> {
                docker.cancel(codec.body(frame, DockerPullCancel.class));
                yield true;
            }
            case DOCKER_IMAGE_REMOVE_REQUEST -> {
                docker.removeImage(codec.body(frame, DockerImageRemoveRequest.class));
                yield true;
            }
            case DOCKER_LIST_REQUEST -> {
                docker.list(codec.body(frame, DockerListRequest.class));
                yield true;
            }
            case DOCKER_LOG_OPEN -> {
                docker.openLog(codec.body(frame, DockerLogOpen.class));
                yield true;
            }
            case DOCKER_LOG_CANCEL -> {
                docker.cancelLog(codec.body(frame, DockerLogCancel.class));
                yield true;
            }
            case DOCKER_EXEC_OPEN -> {
                docker.openExec(codec.body(frame, DockerExecOpen.class));
                yield true;
            }
            case DOCKER_EXEC_INPUT -> {
                docker.inputExec(codec.body(frame, DockerExecInput.class));
                yield true;
            }
            case DOCKER_EXEC_CLOSE -> {
                docker.closeExec(codec.body(frame, DockerExecClose.class));
                yield true;
            }
            case DOCKER_EXEC_CANCEL -> {
                docker.cancelExec(codec.body(frame, DockerExecCancel.class));
                yield true;
            }
            default -> false;
        };
    }

    private boolean handleSwarm(DecodedFrame frame) {
        return switch (frame.type()) {
            case SWARM_LIST_REQUEST -> {
                swarm.list(codec.body(frame, SwarmListRequest.class));
                yield true;
            }
            case SWARM_SERVICE_ACTION_REQUEST -> {
                swarm.change(codec.body(frame, SwarmServiceActionRequest.class));
                yield true;
            }
            case SWARM_SERVICE_UPSERT_REQUEST -> {
                swarm.upsert(codec.body(frame, SwarmServiceUpsertRequest.class));
                yield true;
            }
            case SWARM_LOG_OPEN -> {
                swarm.openLog(codec.body(frame, SwarmLogOpen.class));
                yield true;
            }
            case SWARM_LOG_CANCEL -> {
                swarm.cancelLog(codec.body(frame, DockerLogCancel.class));
                yield true;
            }
            default -> false;
        };
    }

    private boolean handleBuild(DecodedFrame frame) {
        return switch (frame.type()) {
            case BUILD_OPEN -> {
                build.open(codec.body(frame, BuildOpen.class));
                yield true;
            }
            case DOCKER_BUILD_OPEN -> {
                build.openDocker(codec.body(frame, DockerBuildOpen.class));
                yield true;
            }
            case SVN_BUILD_OPEN -> {
                build.openSvn(codec.body(frame, SvnBuildOpen.class));
                yield true;
            }
            case SVN_INFO_REQUEST -> {
                build.info(codec.body(frame, SvnInfoRequest.class));
                yield true;
            }
            case BUILD_CANCEL -> {
                build.cancel(codec.body(frame, BuildCancel.class));
                yield true;
            }
            default -> false;
        };
    }

    private boolean handleService(DecodedFrame frame) {
        return switch (frame.type()) {
            case SERVICE_DEFINITION -> {
                commands.execute(() -> services.definition(codec.body(frame, ServiceDefinitionFrame.class)));
                yield true;
            }
            case SERVICE_DESIRED_STATE -> {
                commands.execute(() -> services.desired(codec.body(frame, ServiceDesiredStateFrame.class)));
                yield true;
            }
            case SERVICE_LOG_REQUEST -> {
                commands.execute(() -> services.logRequest(codec.body(frame, ServiceLogRequest.class)));
                yield true;
            }
            case SERVICE_SNAPSHOT -> {
                commands.execute(() -> services.snapshot(codec.body(frame, ServiceSnapshotFrame.class)));
                yield true;
            }
            default -> false;
        };
    }
}
