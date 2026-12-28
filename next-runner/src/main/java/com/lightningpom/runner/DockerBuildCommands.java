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
package com.lightningpom.runner;

import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.build.BuildJob;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.BuildDaemon.Output;
import com.lightningpom.core.port.DockerBuildDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.BuildLogStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.function.BooleanSupplier;

/**
 * The container half of one run: build the image in the cloned workspace, then push it when its tag names a
 * registry. The Dockerfile is a file the clone wrote, so a configuration that names one the repository does not
 * contain fails here rather than inside the engine's error text.
 */
final class DockerBuildCommands {

    private final DockerBuildDaemon docker;

    DockerBuildCommands(DockerBuildDaemon docker) {
        this.docker = docker;
    }

    /**
     * Cancellation and the deadline are the engine callback's business - {@code buildImage} polls the same
     * flag and closes the stream, so a stopped build does not keep a daemon thread reading a socket.
     */
    int build(BuildJob job, Path source, Output output, Instant deadline, BooleanSupplier cancelled) {
        if (docker == null) {
            throw new BuildFailedException(
                    "DOCKER_UNAVAILABLE", "this runner has no docker engine to build an image with");
        }
        BuildJob.DockerBuild spec = job.docker();
        if (!Files.isRegularFile(source.resolve(spec.dockerfile()))) {
            throw new BuildFailedException("DOCKERFILE_MISSING", "the clone contains no " + spec.dockerfile());
        }
        long remaining = Math.max(1, Duration.between(Instant.now(), deadline).toMillis());
        try {
            String imageId = docker.buildImage(
                    source,
                    spec.dockerfile(),
                    spec.imageTag(),
                    remaining,
                    progress -> output.line(
                            BuildLogStream.STDOUT,
                            progress.status().endsWith("\n") ? progress.status() : progress.status() + "\n"),
                    cancelled);
            // The engine's own id is the one fact the tag does not carry, and the transcript is where an
            // operator looks when a tag is later moved: write it as a final line rather than inventing a frame.
            output.line(BuildLogStream.STDOUT, "Successfully built " + imageId + "\n");
            if (spec.pushRegistryHost() != null) {
                push(spec, output, deadline, cancelled);
            }
            return 0;
        } catch (DockerUnavailableException e) {
            if (cancelled.getAsBoolean()) {
                throw new BuildFailedException("CANCELLED", "the control plane cancelled the build", e);
            }
            throw new BuildFailedException("DOCKER_FAILED", "the docker engine did not finish the build", e);
        }
    }

    /**
     * The push half of a container build: the image the build just tagged is uploaded to the registry its tag
     * names, with the credential the control plane opened for that host. A push failure is its own reason -
     * "the image was built but not delivered" is a different fact from "the build failed", and the tag may
     * already be local when it happens.
     */
    private void push(BuildJob.DockerBuild spec, Output output, Instant deadline, BooleanSupplier cancelled) {
        long remaining = Math.max(1, Duration.between(Instant.now(), deadline).toMillis());
        try {
            docker.pushImage(
                    spec.imageTag(),
                    spec.pushRegistryHost(),
                    new DockerRegistryCredentials(spec.pushUsername(), spec.pushSecret()),
                    remaining,
                    progress -> output.line(
                            BuildLogStream.STDOUT,
                            progress.status().endsWith("\n") ? progress.status() : progress.status() + "\n"),
                    cancelled);
        } catch (DockerUnavailableException e) {
            if (cancelled.getAsBoolean()) {
                throw new BuildFailedException("CANCELLED", "the control plane cancelled the push", e);
            }
            throw new BuildFailedException("PUSH_FAILED", "the registry did not accept the image", e);
        }
    }
}
