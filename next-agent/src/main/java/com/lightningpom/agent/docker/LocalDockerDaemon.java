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
package com.lightningpom.agent.docker;

import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.transport.DockerHttpClient;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerBuildDaemon;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerSwarmDaemon;
import com.lightningpom.core.port.DockerSwarmException;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;

/**
 * The engine on this machine, reached through whatever {@code DOCKER_HOST} or the platform default names.
 *
 * <p>The client is built lazily: constructing this object must not decide whether Docker exists, because the
 * agent creates it before it knows whether it will ever be asked, and a machine without Docker still has to
 * start. The first {@link #version()} is the probe, and it is also the only place a failure is turned into an
 * answer the agent can log.
 *
 * <p>Timeouts are short on purpose. This call happens on the startup path, before the control plane has heard
 * from the agent at all; a socket that accepts and never answers must delay the session by seconds, not by the
 * transport's default half minute.
 */
public final class LocalDockerDaemon implements DockerDaemon, DockerBuildDaemon, DockerSwarmDaemon, AutoCloseable {

    /**
     * How often a followed log stream asks whether the control plane has cancelled it. Short enough that a
     * closed drawer stops pulling from the engine promptly, long enough that the check itself is not a cost.
     */
    private static final long LOG_CANCEL_POLL_MILLIS = 100;

    /** The six purpose-specific clients, their lazy build and their one release. */
    private final DockerClientPool clients;

    public LocalDockerDaemon() {
        this(null, null);
    }

    /** The seam a test uses to point the real client at a socket this process owns. */
    LocalDockerDaemon(DockerClientConfig configured) {
        this(configured, null);
    }

    /**
     * The second seam: a test can answer the engine API without a socket, which is the only way to exercise
     * the exec start handshake on a machine without Docker. Production always passes null.
     */
    LocalDockerDaemon(DockerClientConfig configured, Function<Duration, DockerHttpClient> transports) {
        this.clients = new DockerClientPool(configured, transports);
    }

    @Override
    public synchronized DockerDaemon.Version version() {
        try {
            com.github.dockerjava.api.model.Version answer =
                    clients.listing().versionCmd().exec();
            return new DockerDaemon.Version(
                    text(answer.getApiVersion()),
                    text(answer.getVersion()),
                    text(answer.getOperatingSystem()),
                    text(answer.getArch()));
        } catch (RuntimeException e) {
            // Everything the client can throw - no configuration, a refused socket, a malformed answer -
            // is the same fact to the caller: there is no engine to talk to. The message stays generic
            // because DOCKER_HOST can carry credentials and this string reaches the agent log.
            throw new DockerUnavailableException("the local docker engine did not answer", e);
        }
    }

    @Override
    public List<DockerContainersResult.Container> containers() {
        return DockerListings.containers(clients);
    }

    @Override
    public List<DockerImagesResult.Image> images() {
        return DockerListings.images(clients);
    }

    @Override
    public List<DockerNetworksResult.Network> networks() {
        return DockerListings.networks(clients);
    }

    @Override
    public List<DockerVolumesResult.Volume> volumes() {
        return DockerListings.volumes(clients);
    }

    @Override
    public List<SwarmNodesResult.Node> swarmNodes() {
        return DockerSwarmAdmin.nodes(clients);
    }

    @Override
    public List<SwarmServicesResult.Service> swarmServices() {
        return DockerSwarmAdmin.services(clients);
    }

    @Override
    public List<SwarmTasksResult.Task> swarmTasks() {
        return DockerSwarmAdmin.tasks(clients);
    }

    @Override
    public void changeService(
            SwarmServiceAction action, String serviceId, String confirmName, String image, long version) {
        DockerSwarmAdmin.changeService(clients, action, serviceId, confirmName, image, version);
    }

    @Override
    public String upsertService(SwarmServiceSpec spec, String serviceId, long version) {
        return DockerSwarmAdmin.upsertService(clients, spec, serviceId, version);
    }

    @Override
    public void changeCluster(SwarmServiceAction action, SwarmClusterActionArgs args) {
        DockerSwarmAdmin.changeCluster(clients, action, args);
    }

    @Override
    public void perform(DockerContainerAction action, String containerId, boolean force) {
        DockerContainerActions.perform(clients, action, containerId, force);
    }

    @Override
    public void pullImage(
            String image,
            String registryHost,
            DockerRegistryCredentials credentials,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled) {
        DockerImageCommands.pullImage(clients, image, registryHost, credentials, progress, cancelled);
    }

    @Override
    public String buildImage(
            Path contextDir,
            String dockerfile,
            String imageTag,
            long timeoutMillis,
            Consumer<Progress> progress,
            BooleanSupplier cancelled) {
        return DockerImageCommands.buildImage(
                clients, contextDir, dockerfile, imageTag, timeoutMillis, progress, cancelled);
    }

    @Override
    public void pushImage(
            String imageTag,
            String registryHost,
            DockerRegistryCredentials credentials,
            long timeoutMillis,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled) {
        DockerImageCommands.pushImage(clients, imageTag, registryHost, credentials, timeoutMillis, progress, cancelled);
    }

    @Override
    public void removeImage(String image, boolean force) {
        DockerImageCommands.removeImage(clients, image, force);
    }

    /**
     * Streams one service's or task's logs from the manager. The blocking call and the cancel watcher are the
     * container log path's, reused: the engine streams frames the same way whichever object's logs were asked
     * for, and the target only decides which engine command is issued.
     */
    @Override
    public void logs(
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            Consumer<DockerDaemon.LogChunk> chunks,
            BooleanSupplier cancelled) {
        DockerSwarmAdmin.changingSwarm("streaming logs of " + target + " " + targetId, () -> {
            var command = target == SwarmLogTarget.SERVICE
                    ? clients.listing().logServiceCmd(targetId)
                    : clients.listing().logTaskCmd(targetId);
            command.withStdout(true).withStderr(true).withTail(tail).withFollow(follow);
            LogCallback callback = new LogCallback(chunks, cancelled);
            Thread watcher =
                    Thread.ofVirtual().name("swarm-log-cancel-", 0).start(() -> watchForCancel(callback, cancelled));
            try {
                command.exec(callback);
                callback.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DockerSwarmException(
                        DockerSwarmException.Reason.UNAVAILABLE, "the swarm log stream was interrupted");
            } finally {
                watcher.interrupt();
                callback.close();
            }
            if (cancelled.getAsBoolean()) {
                throw new DockerSwarmException(
                        DockerSwarmException.Reason.UNAVAILABLE,
                        "the swarm log stream was cancelled by the control plane");
            }
            if (callback.failure() != null) {
                throw new DockerSwarmException(DockerSwarmException.Reason.UNAVAILABLE, "the swarm log stream failed");
            }
        });
    }

    /**
     * Streams one container's logs until the engine finishes or the control plane cancels.
     *
     * <p>The engine multiplexes stdout and stderr as frames; each is decoded as UTF-8 and handed to the caller
     * whole. An empty frame is not text and is dropped rather than becoming a frame of its own.
     *
     * <p>The connection is closed from a watcher, not from {@code onNext}: a followed container can be quiet for
     * minutes, and a cancel that waits for the next log line is a cancelled drawer that keeps a socket open.
     * Closing the callback closes the HTTP response under the reader, which is what actually stops the stream.
     */
    @Override
    public void logs(
            String containerId, int tail, boolean follow, Consumer<LogChunk> chunks, BooleanSupplier cancelled) {
        DockerGuard.acting("streaming logs of " + containerId, () -> {
            var command = clients.log()
                    .logContainerCmd(containerId)
                    .withStdOut(true)
                    .withStdErr(true)
                    .withTail(tail)
                    .withFollowStream(follow);
            LogCallback callback = new LogCallback(chunks, cancelled);
            Thread watcher =
                    Thread.ofVirtual().name("docker-log-cancel-", 0).start(() -> watchForCancel(callback, cancelled));
            try {
                command.exec(callback);
                callback.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DockerUnavailableException("the container log stream was interrupted", e);
            } finally {
                watcher.interrupt();
                callback.close();
            }
            // Cancellation outranks the callback's own failure: a stream we asked to close often reports the
            // close as an engine error, and the caller already knows why it ended.
            if (cancelled.getAsBoolean()) {
                throw new DockerUnavailableException(
                        "the container log stream was cancelled by the control plane", null);
            }
            if (callback.failure() != null) {
                throw new DockerUnavailableException("the container log stream failed", callback.failure());
            }
        });
    }

    /**
     * Opens one interactive process inside a container. The engine object is created here and the long attach
     * is left to {@link LocalExecSession#start()}, so the session can answer input that arrives while the
     * engine is still opening.
     *
     * <p>The command crosses as argv: {@code withCmd(String...)} puts every element in the engine's JSON array,
     * and no shell ever parses the concatenation. The user is sent only when it names one, so a blank value
     * means the container's configured user rather than an empty override.
     */
    @Override
    public DockerDaemon.ExecSession exec(
            String containerId,
            String user,
            List<String> command,
            Consumer<ExecOutput> output,
            IntConsumer exit,
            BooleanSupplier cancelled) {
        try {
            var create = clients.listing()
                    .execCreateCmd(containerId)
                    .withAttachStdout(true)
                    .withAttachStderr(true)
                    .withAttachStdin(true)
                    .withTty(false)
                    .withCmd(command.toArray(String[]::new));
            if (user != null && !user.isBlank()) {
                create.withUser(user);
            }
            return new LocalExecSession(clients, containerId, create.exec().getId(), output, exit, cancelled);
        } catch (RuntimeException e) {
            throw new DockerUnavailableException(
                    "the local docker engine did not answer while opening exec in " + containerId, e);
        }
    }

    /**
     * The watcher that makes cancellation independent of engine output. A process waiting for input is silent,
     * so waiting for the next frame before checking the cancel would mean never noticing a closed terminal.
     */
    private static void watchForCancel(LogCallback callback, BooleanSupplier cancelled) {
        try {
            while (!cancelled.getAsBoolean()) {
                Thread.sleep(LOG_CANCEL_POLL_MILLIS);
            }
            callback.close();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        clients.close();
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }
}
