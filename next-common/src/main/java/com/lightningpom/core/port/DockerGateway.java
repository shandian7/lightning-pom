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
package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import java.util.List;
import java.util.function.Consumer;

/**
 * How the control plane reads Docker state off a machine.
 *
 * <p>Four listing methods rather than one generic {@code list(resource)}: each answer has its own record, and
 * a caller that wants containers should not be able to receive volumes because it passed the wrong string.
 * The wire has one request frame carrying the resource; that flattening stops here. The log stream is the
 * one read that is not a list: it stays open, so it hands back a handle instead of an answer.
 *
 * <p>Every method throws {@link AgentUnreachableException} when the machine has no live session and
 * {@link DockerRejectedException} when it has one that cannot serve the request. No method writes the
 * audit chain: a read is not an event somebody caused.
 */
public interface DockerGateway {

    DockerListing<DockerContainersResult.Container> containers(AgentRecord agent);

    DockerListing<DockerImagesResult.Image> images(AgentRecord agent);

    DockerListing<DockerNetworksResult.Network> networks(AgentRecord agent);

    DockerListing<DockerVolumesResult.Volume> volumes(AgentRecord agent);

    /**
     * Opens one container's logs and returns while the stream is still running; chunks and its single terminal
     * arrive on {@code listener}. Both modes finish with a callback: a snapshot closes when the engine delivered
     * the requested history, and a followed stream closes when the container stops or the caller closes the
     * handle. The gateway owns the request id and the wire; the caller owns the handle.
     *
     * <p>Unlike a pull, nothing here blocks for the stream's lifetime: a follow can outlive any deadline the
     * platform could pick, so ending it is the handle's job (or the session's). A snapshot is bounded by the
     * gateway's own timeout and reports {@code TIMED_OUT} through {@link DockerLogListener#failed}.
     *
     * @throws AgentUnreachableException when the machine has no live session, or the frame could not be sent
     * @throws DockerRejectedException with {@code NOT_SUPPORTED} when the agent never advertised docker, so no
     *     frame was sent
     */
    DockerLogStream openLogs(
            AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener);

    /**
     * Opens one interactive program inside a container and returns while it is still running; output, its single
     * exit and any failure arrive on {@code listener}. The returned handle writes stdin, closes it, and stops the
     * process, and closing it is what tells the machine to stop working for a terminal nobody reads any more.
     *
     * <p>{@code command} is argv, never a shell string: every element is one argument the engine receives.
     * {@code user} null or blank means the container's configured user. The bounds are the wire record's; this
     * method is where they are applied with the request id it mints.
     *
     * <p>Nothing here blocks for the process's lifetime: a terminal can wait for input longer than any deadline
     * the platform could pick, so ending it is the handle's job (or the session's). A second open while one is
     * running is the machine's {@code BUSY} answer to this one, not a queue.
     *
     * @throws AgentUnreachableException when the machine has no live session, or the frame could not be sent
     * @throws DockerRejectedException with {@code NOT_SUPPORTED} when the agent never advertised docker, so no
     *     frame was sent
     */
    DockerExec openExec(
            AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener);

    /**
     * Moves one container to a new state. A write, so the caller records it; the gateway itself only carries
     * the request and its answer.
     *
     * @throws DockerRejectedException when the agent did not advertise docker, the engine refused, or no
     *     answer arrived in time
     */
    void act(AgentRecord agent, DockerContainerAction action, String containerId, boolean force);

    /**
     * Pulls one image and reports each progress frame the engine emits. Blocks until the pull finishes:
     * the caller decides whether that is a request thread or a worker. {@code credentials} is null for a
     * public image, and {@code registryHost} is the canonical registry the image names - the address the
     * agent attaches to the credential so the engine cannot offer it to another host.
     *
     * @throws DockerRejectedException when the agent did not advertise docker, the engine refused, or the
     *     pull outlived the gateway's own deadline
     */
    void pull(
            AgentRecord agent,
            String image,
            String registryHost,
            DockerRegistryCredentials credentials,
            Consumer<DockerPullProgress> progress);

    /** Deletes one image; {@code force} is what removes an image containers still reference. */
    void removeImage(AgentRecord agent, String image, boolean force);
}
