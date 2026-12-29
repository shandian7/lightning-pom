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
import com.github.dockerjava.api.model.AuthConfig;
import com.github.dockerjava.api.model.BuildResponseItem;
import com.github.dockerjava.api.model.PullResponseItem;
import com.github.dockerjava.api.model.PushResponseItem;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.core.support.BestEffort;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The image commands that own a response stream: pull, build, push, remove. Every one of them translates the
 * engine's own failure into the one answer the caller knows how to use, keeps the operator's progress bar moving,
 * and stops when the control plane cancels.
 *
 * <p>The streams are long-lived; the deadline is a backstop for an agent whose socket died before the cancel
 * arrived, so the transfer cannot outlive every party that wanted it.
 */
final class DockerImageCommands {

    /**
     * The pull's own deadline, aligned with the control plane's fifteen minutes. The control plane stops waiting
     * and sends a cancel; this is the backstop for an agent whose socket died before the cancel arrived, so the
     * download cannot outlive every party that wanted it.
     */
    static final long PULL_TIMEOUT_MILLIS = Duration.ofMinutes(15).toMillis();

    /** The frame's own ceiling; a build asked for longer than this is already refused before it gets here. */
    static final long BUILD_TIMEOUT_CEILING_MILLIS = Duration.ofHours(24).toMillis();

    private DockerImageCommands() {}

    static void pullImage(
            DockerClientPool clients,
            String image,
            String registryHost,
            DockerRegistryCredentials credentials,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled) {
        DockerGuard.acting("pulling " + image, () -> {
            var command = clients.pull().pullImageCmd(image);
            if (credentials != null) {
                command.withAuthConfig(pullAuth(credentials, registryHost));
            }
            ProgressThrottle throttle = new ProgressThrottle(progress);
            PullImageResultCallback callback = pullCallback(throttle, cancelled);
            runCommand(() -> command.exec(callback), callback, PULL_TIMEOUT_MILLIS, "the image pull");
            // The last status of a pull usually arrives inside a closed window. Without this the bar would stop one
            // step short of "Pull complete" exactly when the operator is watching it finish.
            throttle.flush();
            if (cancelled.getAsBoolean()) {
                throw new DockerUnavailableException("the image pull was cancelled by the control plane", null);
            }
        });
    }

    private static AuthConfig pullAuth(DockerRegistryCredentials credentials, String registryHost) {
        AuthConfig auth = new AuthConfig().withUsername(credentials.username()).withPassword(credentials.secret());
        // The address is what ties the header to the registry the control plane resolved it for. Without
        // it the engine decides by the reference alone, which is the pairing the control plane just
        // refused to guess; carrying it keeps both ends on the same answer.
        if (registryHost != null && !registryHost.isBlank()) {
            auth.withRegistryAddress(registryHost);
        }
        return auth;
    }

    private static PullImageResultCallback pullCallback(ProgressThrottle throttle, BooleanSupplier cancelled) {
        return new PullImageResultCallback() {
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
                Long current = detail == null ? null : detail.getCurrent();
                Long total = detail == null ? null : detail.getTotal();
                throttle.tick(text(item.getStatus()), current == null ? 0L : current, total == null ? 0L : total);
                super.onNext(item);
            }
        };
    }

    static String buildImage(
            DockerClientPool clients,
            Path contextDir,
            String dockerfile,
            String imageTag,
            long timeoutMillis,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled) {
        var built = new AtomicReference<String>();
        DockerGuard.acting("building " + imageTag, () -> {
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
            var callback = buildCallback(progress, cancelled, failure, imageIdRef);
            runCommand(() -> command.exec(callback), callback, ceiling, "the image build");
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

    private static ResultCallback.Adapter<BuildResponseItem> buildCallback(
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled,
            AtomicReference<String> failure,
            AtomicReference<String> imageIdRef) {
        return new ResultCallback.Adapter<BuildResponseItem>() {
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
    }

    static void pushImage(
            DockerClientPool clients,
            String imageTag,
            String registryHost,
            DockerRegistryCredentials credentials,
            long timeoutMillis,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled) {
        DockerGuard.acting("pushing " + imageTag, () -> {
            long ceiling = Math.min(
                    timeoutMillis <= 0 ? BUILD_TIMEOUT_CEILING_MILLIS : timeoutMillis, BUILD_TIMEOUT_CEILING_MILLIS);
            var command = clients.push().pushImageCmd(imageTag);
            command.withAuthConfig(new AuthConfig()
                    .withUsername(credentials.username())
                    .withPassword(credentials.secret())
                    .withRegistryAddress(registryHost));
            var failure = new AtomicReference<Throwable>();
            var callback = pushCallback(progress, cancelled, failure);
            runCommand(() -> command.exec(callback), callback, ceiling, "the image push");
            if (!cancelled.getAsBoolean() && failure.get() != null) {
                throw new DockerUnavailableException(failure.get().getMessage(), failure.get());
            }
            if (cancelled.getAsBoolean()) {
                throw new DockerUnavailableException("the image push was cancelled by the control plane", null);
            }
        });
    }

    private static ResultCallback.Adapter<PushResponseItem> pushCallback(
            Consumer<DockerDaemon.Progress> progress, BooleanSupplier cancelled, AtomicReference<Throwable> failure) {
        return new ResultCallback.Adapter<PushResponseItem>() {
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
    }

    private interface DockerStream {
        void exec() throws IOException, InterruptedException;
    }

    private static void runCommand(
            DockerStream exec, ResultCallback.Adapter<?> callback, long timeoutMillis, String action) {
        try {
            exec.exec();
            if (!callback.awaitCompletion(timeoutMillis, TimeUnit.MILLISECONDS)) {
                callback.close();
                throw new DockerUnavailableException(
                        action + " ran past " + timeoutMillis + "ms and was stopped", null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DockerUnavailableException(action + " was interrupted", e);
        } catch (IOException e) {
            throw new DockerUnavailableException(action + " could not be stopped", e);
        }
    }

    static void removeImage(DockerClientPool clients, String image, boolean force) {
        DockerGuard.acting(
                "removing image " + image,
                () -> clients.listing().removeImageCmd(image).withForce(force).exec());
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }
}
