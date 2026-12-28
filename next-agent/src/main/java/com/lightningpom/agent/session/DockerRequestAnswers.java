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

import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerFailure;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerListRequest;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullRequest;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.MsgType;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The request/answer frames that are answered inline off the executor: one listing, one container action, one
 * image pull with its throttled progress, and one image removal. An engine failure is a failure frame, never an
 * ERROR frame - the control plane refuses ERROR on the agent endpoint.
 */
final class DockerRequestAnswers {

    /** The one sentence an agent without a probed engine answers: a capability it never advertised. */
    static final String NO_ENGINE = "this agent serves no docker engine";

    private final DockerDaemon docker;
    private final AgentFrameSender sender;
    private final Map<String, AtomicBoolean> pullCancels;

    DockerRequestAnswers(DockerDaemon docker, AgentFrameSender sender, Map<String, AtomicBoolean> pullCancels) {
        this.docker = docker;
        this.sender = sender;
        this.pullCancels = pullCancels;
    }

    /** Answers one Docker listing, including the answer that there is nothing to ask. */
    void list(DockerListRequest request) {
        if (docker == null) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), NO_ENGINE));
            return;
        }
        try {
            switch (request.resource()) {
                case CONTAINERS -> {
                    AgentFrameCap.Capped<DockerContainersResult.Container> capped =
                            AgentFrameCap.capped(docker.containers());
                    sender.send(
                            MsgType.DOCKER_CONTAINERS_RESULT,
                            new DockerContainersResult(request.requestId(), capped.items(), capped.truncated()));
                }
                case IMAGES -> {
                    AgentFrameCap.Capped<DockerImagesResult.Image> capped = AgentFrameCap.capped(docker.images());
                    sender.send(
                            MsgType.DOCKER_IMAGES_RESULT,
                            new DockerImagesResult(request.requestId(), capped.items(), capped.truncated()));
                }
                case NETWORKS -> {
                    AgentFrameCap.Capped<DockerNetworksResult.Network> capped = AgentFrameCap.capped(docker.networks());
                    sender.send(
                            MsgType.DOCKER_NETWORKS_RESULT,
                            new DockerNetworksResult(request.requestId(), capped.items(), capped.truncated()));
                }
                case VOLUMES -> {
                    AgentFrameCap.Capped<DockerVolumesResult.Volume> capped = AgentFrameCap.capped(docker.volumes());
                    sender.send(
                            MsgType.DOCKER_VOLUMES_RESULT,
                            new DockerVolumesResult(request.requestId(), capped.items(), capped.truncated()));
                }
            }
        } catch (RuntimeException e) {
            sender.send(MsgType.DOCKER_FAILED, DockerFailureClassifier.failure(request.requestId(), e));
        }
    }

    /** Carries out one container action and answers with the request id, or with the one failure sentence. */
    void action(DockerActionRequest request) {
        if (docker == null) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), NO_ENGINE));
            return;
        }
        try {
            docker.perform(request.action(), request.containerId(), request.force());
            sender.send(
                    MsgType.DOCKER_ACTION_RESULT,
                    new DockerActionResult(request.requestId(), request.action(), request.containerId()));
        } catch (RuntimeException e) {
            sender.send(MsgType.DOCKER_FAILED, DockerFailureClassifier.failure(request.requestId(), e));
        }
    }

    /**
     * Pulls one image, reporting each throttled tick as its own frame. Progress is advisory: a tick that
     * cannot be sent is swallowed so a broken progress bar cannot abort a download that is still working.
     */
    void pull(DockerPullRequest request) {
        if (docker == null) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), NO_ENGINE));
            return;
        }
        AtomicBoolean cancelled = new AtomicBoolean(false);
        pullCancels.put(request.requestId(), cancelled);
        try {
            var auth = request.auth();
            docker.pullImage(
                    request.image(),
                    request.registryHost(),
                    auth == null ? null : new DockerRegistryCredentials(auth.username(), auth.secret()),
                    tick -> sender.sendQuietly(
                            MsgType.DOCKER_PULL_PROGRESS,
                            new DockerPullProgress(request.requestId(), tick.status(), tick.current(), tick.total())),
                    cancelled::get);
            sender.send(MsgType.DOCKER_PULL_RESULT, new DockerPullResult(request.requestId(), request.image()));
        } catch (RuntimeException e) {
            sender.send(MsgType.DOCKER_FAILED, DockerFailureClassifier.failure(request.requestId(), e));
        } finally {
            pullCancels.remove(request.requestId());
        }
    }

    void remove(DockerImageRemoveRequest request) {
        if (docker == null) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), NO_ENGINE));
            return;
        }
        try {
            docker.removeImage(request.image(), request.force());
            sender.send(
                    MsgType.DOCKER_IMAGE_REMOVE_RESULT,
                    new DockerImageRemoveResult(request.requestId(), request.image()));
        } catch (RuntimeException e) {
            sender.send(MsgType.DOCKER_FAILED, DockerFailureClassifier.failure(request.requestId(), e));
        }
    }
}
