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

import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.PullImageResultCallback;
import com.github.dockerjava.api.exception.BadRequestException;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotAcceptableException;
import com.github.dockerjava.api.model.AuthConfig;
import com.github.dockerjava.api.model.BuildResponseItem;
import com.github.dockerjava.api.model.PullResponseItem;
import com.github.dockerjava.api.model.PushResponseItem;
import com.github.dockerjava.api.model.SwarmNode;
import com.github.dockerjava.api.model.SwarmNodeAvailability;
import com.github.dockerjava.api.model.SwarmNodeRole;
import com.github.dockerjava.api.model.SwarmNodeSpec;
import com.github.dockerjava.api.model.SwarmSpec;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.transport.DockerHttpClient;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerBuildDaemon;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerSwarmDaemon;
import com.lightningpom.core.port.DockerSwarmException;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.core.support.BestEffort;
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
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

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
     * The pull's own deadline, aligned with the control plane's fifteen minutes. The control plane stops waiting
     * and sends a cancel; this is the backstop for an agent whose socket died before the cancel arrived, so the
     * download cannot outlive every party that wanted it.
     */
    private static final long PULL_TIMEOUT_MILLIS = Duration.ofMinutes(15).toMillis();

    /** The frame's own ceiling; a build asked for longer than this is already refused before it gets here. */
    private static final long BUILD_TIMEOUT_CEILING_MILLIS =
            Duration.ofHours(24).toMillis();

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
        return reading(
                "containers",
                () -> clients.listing().listContainersCmd().withShowAll(true).exec().stream()
                        .map(container -> new DockerContainersResult.Container(
                                text(container.getId()),
                                firstName(container.getNames()),
                                text(container.getImage()),
                                text(container.getState()),
                                text(container.getStatus())))
                        .toList());
    }

    @Override
    public List<DockerImagesResult.Image> images() {
        return reading(
                "images",
                () -> clients.listing().listImagesCmd().exec().stream()
                        .map(image -> new DockerImagesResult.Image(
                                text(image.getId()),
                                tags(image.getRepoTags()),
                                image.getSize() == null ? 0L : image.getSize(),
                                image.getCreated() == null ? 0L : image.getCreated()))
                        .toList());
    }

    @Override
    public List<DockerNetworksResult.Network> networks() {
        return reading(
                "networks",
                () -> clients.listing().listNetworksCmd().exec().stream()
                        .map(network -> new DockerNetworksResult.Network(
                                text(network.getId()),
                                text(network.getName()),
                                text(network.getDriver()),
                                text(network.getScope())))
                        .toList());
    }

    @Override
    public List<DockerVolumesResult.Volume> volumes() {
        return reading("volumes", () -> {
            var response = clients.listing().listVolumesCmd().exec();
            if (response.getVolumes() == null) {
                return List.<DockerVolumesResult.Volume>of();
            }
            return response.getVolumes().stream()
                    .map(volume -> new DockerVolumesResult.Volume(
                            text(volume.getName()), text(volume.getDriver()), text(volume.getMountpoint())))
                    .toList();
        });
    }

    /**
     * The cluster's nodes, as the manager's engine describes them.
     *
     * <p>A machine that is not a manager is refused by the engine itself, and that refusal is the answer: the
     * platform keeps no copy of the cluster and cannot know before asking.
     */
    @Override
    public List<SwarmNodesResult.Node> swarmNodes() {
        return readingSwarm(
                "nodes",
                () -> clients.listing().listSwarmNodesCmd().exec().stream()
                        .map(node -> new SwarmNodesResult.Node(
                                text(node.getId()),
                                text(
                                        node.getSpec() == null
                                                ? null
                                                : node.getSpec().getName()),
                                text(
                                        node.getStatus() == null
                                                ? null
                                                : node.getStatus().getAddress()),
                                name(
                                        node.getStatus() == null
                                                ? null
                                                : node.getStatus().getState()),
                                name(
                                        node.getSpec() == null
                                                ? null
                                                : node.getSpec().getRole()),
                                name(
                                        node.getSpec() == null
                                                ? null
                                                : node.getSpec().getAvailability())))
                        .toList());
    }

    /** The services the cluster runs, as the manager's engine describes them. */
    @Override
    public List<SwarmServicesResult.Service> swarmServices() {
        return readingSwarm(
                "services",
                () -> clients.listing().listServicesCmd().exec().stream()
                        .map(service -> {
                            var spec = service.getSpec();
                            return new SwarmServicesResult.Service(
                                    text(service.getId()),
                                    text(spec == null ? null : spec.getName()),
                                    text(SwarmSpecMapping.image(spec)),
                                    name(SwarmSpecMapping.mode(spec)),
                                    SwarmSpecMapping.replicas(spec),
                                    spec == null ? null : SwarmSpecMapping.toWireSpec(spec),
                                    service.getVersion() == null
                                            ? null
                                            : service.getVersion().getIndex());
                        })
                        .toList());
    }

    /** The tasks the cluster is running right now, as the manager's engine describes them. */
    @Override
    public List<SwarmTasksResult.Task> swarmTasks() {
        return readingSwarm(
                "tasks",
                () -> clients.listing().listTasksCmd().exec().stream()
                        .map(task -> new SwarmTasksResult.Task(
                                text(task.getId()),
                                text(task.getName()),
                                text(task.getServiceId()),
                                text(task.getNodeId()),
                                name(task.getDesiredState()),
                                task.getStatus() == null
                                        ? ""
                                        : name(task.getStatus().getState())))
                        .toList());
    }

    /**
     * Changes one service after checking the two facts only the engine owns: the service's name (the removal
     * echo) and its current version (the update's optimistic token). A caller that guessed either gets a
     * refusal here, before the engine is asked to change anything.
     */
    @Override
    public void changeService(
            SwarmServiceAction action, String serviceId, String confirmName, String image, long version) {
        changingSwarm(action.name().toLowerCase(Locale.ROOT) + " " + serviceId, () -> {
            var service = clients.listing().inspectServiceCmd(serviceId).exec();
            switch (action) {
                case REMOVE -> {
                    String actual = service.getSpec() == null
                            ? ""
                            : text(service.getSpec().getName());
                    if (!actual.equals(confirmName)) {
                        throw new DockerSwarmException(
                                DockerSwarmException.Reason.REJECTED, "confirmName does not name this service");
                    }
                    clients.listing().removeServiceCmd(serviceId).exec();
                }
                case IMAGE_UPDATE -> {
                    long current =
                            service.getVersion() == null || service.getVersion().getIndex() == null
                                    ? -1
                                    : service.getVersion().getIndex();
                    if (current != version) {
                        throw new DockerSwarmException(
                                DockerSwarmException.Reason.REJECTED,
                                "the service changed while the update was in flight");
                    }
                    var spec = service.getSpec();
                    if (spec == null
                            || spec.getTaskTemplate() == null
                            || spec.getTaskTemplate().getContainerSpec() == null) {
                        throw new DockerSwarmException(
                                DockerSwarmException.Reason.REJECTED, "the service has no image to replace");
                    }
                    var container = spec.getTaskTemplate().getContainerSpec().withImage(image);
                    var changed = spec.withTaskTemplate(spec.getTaskTemplate().withContainerSpec(container));
                    clients.listing()
                            .updateServiceCmd(serviceId, changed)
                            .withVersion(version)
                            .exec();
                }
            }
        });
    }

    /** Creates a service from the whole spec, or rewrites one at the version it was read at. */
    @Override
    public String upsertService(SwarmServiceSpec spec, String serviceId, long version) {
        return changingSwarmReturning("upsert " + spec.name(), () -> {
            var engineSpec = SwarmSpecMapping.toEngineSpec(spec);
            if (serviceId == null) {
                var response = clients.listing().createServiceCmd(engineSpec).exec();
                return text(response.getId());
            }
            clients.listing()
                    .updateServiceCmd(serviceId, engineSpec)
                    .withVersion(version)
                    .exec();
            return serviceId;
        });
    }

    /**
     * Runs one cluster-scoped action against the engine. The two echoes that only the engine can confirm are
     * checked here, next to it: {@code LEAVE} against the swarm's current id, {@code REMOVE_NODE} against the
     * node list. A mismatch is a refusal, not a discarded request.
     */
    @Override
    public void changeCluster(SwarmServiceAction action, SwarmClusterActionArgs args) {
        changingSwarm("change the swarm " + action, () -> {
            switch (action) {
                case INIT ->
                    clients.listing()
                            .initializeSwarmCmd(new SwarmSpec())
                            .withListenAddr(args.listenAddr())
                            .withAdvertiseAddr(args.advertiseAddr())
                            .withForceNewCluster(Boolean.TRUE.equals(args.force()))
                            .exec();
                case JOIN ->
                    clients.listing()
                            .joinSwarmCmd()
                            .withRemoteAddrs(args.remoteAddrs())
                            .withJoinToken(args.joinToken())
                            .withListenAddr(args.listenAddr())
                            .withAdvertiseAddr(args.advertiseAddr())
                            .exec();
                case LEAVE -> {
                    String current =
                            text(clients.listing().inspectSwarmCmd().exec().getId());
                    if (!current.equals(args.confirmSwarmId())) {
                        throw new DockerSwarmException(
                                DockerSwarmException.Reason.REJECTED, "confirmSwarmId does not name this cluster");
                    }
                    clients.listing()
                            .leaveSwarmCmd()
                            .withForceEnabled(args.force())
                            .exec();
                }
                case REMOVE_NODE -> {
                    node(args.nodeId());
                    clients.listing().removeSwarmNodeCmd(args.nodeId()).exec();
                }
                case UPDATE_NODE -> {
                    var node = node(args.nodeId());
                    var spec = new SwarmNodeSpec()
                            .withAvailability(
                                    args.availability() == null
                                            ? null
                                            : SwarmNodeAvailability.valueOf(args.availability()))
                            .withRole(args.role() == null ? null : SwarmNodeRole.valueOf(args.role()));
                    clients.listing()
                            .updateSwarmNodeCmd()
                            .withSwarmNodeId(args.nodeId())
                            .withSwarmNodeSpec(spec)
                            .withVersion(
                                    node.getVersion() == null
                                            ? null
                                            : node.getVersion().getIndex())
                            .exec();
                }
                default ->
                    throw new DockerSwarmException(
                            DockerSwarmException.Reason.REJECTED, action + " is not a cluster action");
            }
        });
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
        changingSwarm("streaming logs of " + target + " " + targetId, () -> {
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

    /** The node row the update/removal needs, or the engine's refusal that no such node is in this cluster. */
    private SwarmNode node(String nodeId) {
        return clients.listing().listSwarmNodesCmd().exec().stream()
                .filter(candidate -> nodeId.equals(candidate.getId()))
                .findFirst()
                .orElseThrow(() -> new DockerSwarmException(
                        DockerSwarmException.Reason.REJECTED, "no node " + nodeId + " in this cluster"));
    }

    @Override
    public void perform(DockerContainerAction action, String containerId, boolean force) {
        acting(action.name().toLowerCase(Locale.ROOT) + " " + containerId, () -> {
            switch (action) {
                case START -> clients.listing().startContainerCmd(containerId).exec();
                case STOP -> clients.listing().stopContainerCmd(containerId).exec();
                case RESTART ->
                    clients.listing().restartContainerCmd(containerId).exec();
                case PAUSE -> clients.listing().pauseContainerCmd(containerId).exec();
                case UNPAUSE ->
                    clients.listing().unpauseContainerCmd(containerId).exec();
                case REMOVE ->
                    clients.listing()
                            .removeContainerCmd(containerId)
                            .withForce(force)
                            .exec();
            }
        });
    }

    @Override
    public void pullImage(
            String image,
            String registryHost,
            DockerRegistryCredentials credentials,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled) {
        acting("pulling " + image, () -> {
            var command = clients.pull().pullImageCmd(image);
            if (credentials != null) {
                AuthConfig auth =
                        new AuthConfig().withUsername(credentials.username()).withPassword(credentials.secret());
                // The address is what ties the header to the registry the control plane resolved it for. Without
                // it the engine decides by the reference alone, which is the pairing the control plane just
                // refused to guess; carrying it keeps both ends on the same answer.
                if (registryHost != null && !registryHost.isBlank()) {
                    auth.withRegistryAddress(registryHost);
                }
                command.withAuthConfig(auth);
            }
            ProgressThrottle throttle = new ProgressThrottle(progress);
            var callback = new PullImageResultCallback() {
                @Override
                public void onNext(PullResponseItem item) {
                    if (cancelled.getAsBoolean()) {
                        // Closing the callback closes the HTTP stream under it, which is what actually stops the
                        // download. Returning without closing would leave the engine pulling into a socket nobody
                        // drains, which is the behaviour this frame exists to end.
                        BestEffort.close(this::close, "image pull callback");
                        return;
                    }
                    var detail = item.getProgressDetail();
                    throttle.tick(
                            text(item.getStatus()),
                            detail == null || detail.getCurrent() == null ? 0L : detail.getCurrent(),
                            detail == null || detail.getTotal() == null ? 0L : detail.getTotal());
                    super.onNext(item);
                }
            };
            try {
                command.exec(callback);
                if (!callback.awaitCompletion(PULL_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                    callback.close();
                    throw new DockerUnavailableException(
                            "the image pull ran past " + PULL_TIMEOUT_MILLIS + "ms and was stopped", null);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DockerUnavailableException("the image pull was interrupted", e);
            } catch (IOException e) {
                throw new DockerUnavailableException("the image pull could not be stopped", e);
            }
            // The last status of a pull usually arrives inside a closed window. Without this the bar would stop one
            // step short of "Pull complete" exactly when the operator is watching it finish.
            throttle.flush();
            if (cancelled.getAsBoolean()) {
                throw new DockerUnavailableException("the image pull was cancelled by the control plane", null);
            }
        });
    }

    @Override
    public String buildImage(
            Path contextDir,
            String dockerfile,
            String imageTag,
            long timeoutMillis,
            Consumer<Progress> progress,
            BooleanSupplier cancelled) {
        var built = new AtomicReference<String>();
        acting("building " + imageTag, () -> {
            if (!contextDir.toFile().isDirectory()) {
                throw new DockerUnavailableException("the build context is not a directory", null);
            }
            long ceiling = Math.min(
                    timeoutMillis <= 0 ? BUILD_TIMEOUT_CEILING_MILLIS : timeoutMillis, BUILD_TIMEOUT_CEILING_MILLIS);
            /*
             * The Dockerfile has to travel as a file inside the context, not as a path string: withDockerfilePath
             * only sets a query parameter and leaves the request body empty, which a fake engine that ignores the
             * body cannot notice and a real engine answers with "Cannot locate specified Dockerfile".
             * withDockerfile(File) makes docker-java archive the context around it.
             *
             * The path is deliberately not stat-ed here. Core's BuildConfig already refuses an absolute or
             * traversal-bearing dockerfile, and the architecture gate keeps Files out of this package so that no
             * adapter grows a second admission point the file face never sees. A context that does not contain
             * the named file is answered by the engine, and that answer is translated like any other refusal.
             */
            Path context = contextDir.toAbsolutePath().normalize();
            var command = clients.build()
                    .buildImageCmd()
                    .withBaseDirectory(context.toFile())
                    .withDockerfile(context.resolve(dockerfile).toFile())
                    .withTags(Set.of(imageTag))
                    .withRemove(true);
            var failure = new AtomicReference<String>();
            var imageIdRef = new AtomicReference<String>();
            var callback = new ResultCallback.Adapter<BuildResponseItem>() {
                @Override
                public void onNext(BuildResponseItem item) {
                    if (cancelled.getAsBoolean()) {
                        // Closing the callback closes the HTTP stream under it, which is what stops the engine
                        // building into a socket nobody drains. The same move pullImage makes.
                        BestEffort.close(this::close, "image build callback");
                        return;
                    }
                    var error = item.getErrorDetail();
                    if (error != null) failure.set(error.getMessage());
                    if (item.isBuildSuccessIndicated()) imageIdRef.set(item.getImageId());
                    String line = item.getStream();
                    if (line != null && !line.isBlank()) {
                        // Engine lines already carry their own newlines; the frame adds one per chunk.
                        progress.accept(new DockerDaemon.Progress(line.stripTrailing(), 0L, 0L));
                    }
                }
            };
            try {
                command.exec(callback);
                if (!callback.awaitCompletion(ceiling, TimeUnit.MILLISECONDS)) {
                    callback.close();
                    throw new DockerUnavailableException(
                            "the image build ran past " + ceiling + "ms and was stopped", null);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DockerUnavailableException("the image build was interrupted", e);
            } catch (IOException e) {
                throw new DockerUnavailableException("the image build could not be stopped", e);
            }
            if (failure.get() != null) throw new DockerUnavailableException(failure.get(), null);
            if (cancelled.getAsBoolean()) {
                throw new DockerUnavailableException("the image build was cancelled by the control plane", null);
            }
            String imageId = imageIdRef.get();
            if (imageId == null || imageId.isBlank()) {
                throw new DockerUnavailableException("the engine finished the build without an image id", null);
            }
            built.set(imageId);
        });
        return built.get();
    }

    @Override
    public void pushImage(
            String imageTag,
            String registryHost,
            DockerRegistryCredentials credentials,
            long timeoutMillis,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled) {
        acting("pushing " + imageTag, () -> {
            long ceiling = Math.min(
                    timeoutMillis <= 0 ? BUILD_TIMEOUT_CEILING_MILLIS : timeoutMillis, BUILD_TIMEOUT_CEILING_MILLIS);
            var command = clients.push().pushImageCmd(imageTag);
            command.withAuthConfig(new AuthConfig()
                    .withUsername(credentials.username())
                    .withPassword(credentials.secret())
                    .withRegistryAddress(registryHost));
            var failure = new AtomicReference<Throwable>();
            var callback = new ResultCallback.Adapter<PushResponseItem>() {
                @Override
                public void onNext(PushResponseItem item) {
                    if (cancelled.getAsBoolean()) {
                        BestEffort.close(this::close, "image push callback");
                        return;
                    }
                    var error = item.getErrorDetail();
                    if (error != null) throw new DockerUnavailableException(error.getMessage(), null);
                    String status = item.getStatus();
                    if (status != null && !status.isBlank()) {
                        progress.accept(new DockerDaemon.Progress(status.stripTrailing(), 0L, 0L));
                    }
                }

                @Override
                public void onError(Throwable throwable) {
                    failure.compareAndSet(null, throwable);
                }
            };
            try {
                command.exec(callback);
                if (!callback.awaitCompletion(ceiling, TimeUnit.MILLISECONDS)) {
                    callback.close();
                    throw new DockerUnavailableException(
                            "the image push ran past " + ceiling + "ms and was stopped", null);
                }
                if (!cancelled.getAsBoolean() && failure.get() != null)
                    throw new DockerUnavailableException(failure.get().getMessage(), failure.get());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DockerUnavailableException("the image push was interrupted", e);
            } catch (IOException e) {
                throw new DockerUnavailableException("the image push could not be stopped", e);
            }
            if (cancelled.getAsBoolean()) {
                throw new DockerUnavailableException("the image push was cancelled by the control plane", null);
            }
        });
    }

    @Override
    public void removeImage(String image, boolean force) {
        acting(
                "removing image " + image,
                () -> clients.listing().removeImageCmd(image).withForce(force).exec());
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
        acting("streaming logs of " + containerId, () -> {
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

    /**
     * Runs one engine call and turns every way it can fail into the one answer the caller knows how to use.
     * The resource is named only in the sentence; the host never appears (see {@link #version()}).
     */
    private static <T> T reading(String resource, Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            throw new DockerUnavailableException("the local docker engine did not answer while listing " + resource, e);
        }
    }

    private static void acting(String what, Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            throw new DockerUnavailableException("the local docker engine did not answer while " + what, e);
        }
    }

    /** The engine's first name with the leading slash its API adds; empty rather than null when it has none. */
    private static String firstName(String[] names) {
        if (names == null || names.length == 0 || names[0] == null) {
            return "";
        }
        String first = names[0];
        return first.startsWith("/") ? first.substring(1) : first;
    }

    /** Tags can be absent (dangling images) and can contain nulls; neither should reach the wire. */
    private static List<String> tags(String[] repoTags) {
        if (repoTags == null) {
            return List.of();
        }
        return Arrays.stream(repoTags).filter(Objects::nonNull).toList();
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    /** The engine's own name for an enum value; empty rather than null when the engine left it out. */
    private static String name(Enum<?> value) {
        return value == null ? "" : value.name();
    }

    /**
     * Runs one Swarm listing and turns every way it can fail into the one answer the caller knows how to use.
     *
     * <p>The engine decides whether this machine can answer: a machine that is not a Swarm manager is refused
     * by the engine itself, and a machine whose socket is dead is refused by nobody. Both are "this machine
     * cannot answer", while a question the engine understood and refused is a different fact with a different
     * next step - which is why the two are different reasons.
     */
    private static <T> T readingSwarm(String resource, Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            throw new DockerSwarmException(
                    swarmReason(e), "the local docker engine did not answer while listing the swarm " + resource);
        }
    }

    /**
     * Runs one Swarm change. A refusal raised here - a confirm name that did not match, a stale version - is
     * already classified and travels unchanged; only a failure that came from the engine socket is mapped.
     */
    private static void changingSwarm(String what, Runnable call) {
        changingSwarmReturning(what, () -> {
            call.run();
            return null;
        });
    }

    /** The value-carrying sibling of {@link #changingSwarm}: same classification, one answer to return. */
    private static <T> T changingSwarmReturning(String what, Supplier<T> call) {
        try {
            return call.get();
        } catch (DockerSwarmException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new DockerSwarmException(swarmReason(e), "the local docker engine did not answer while " + what);
        }
    }

    /** The engine's own refusals are the engine's; anything else is this machine not answering. */
    private static DockerSwarmException.Reason swarmReason(RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof BadRequestException
                    || cause instanceof NotAcceptableException
                    || cause instanceof ConflictException) {
                return DockerSwarmException.Reason.REJECTED;
            }
        }
        return DockerSwarmException.Reason.UNAVAILABLE;
    }
}
