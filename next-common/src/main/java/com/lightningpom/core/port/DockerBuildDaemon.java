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

import com.lightningpom.core.docker.DockerRegistryCredentials;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The engine's build verb, as the runner uses it.
 *
 * <p>Separate from {@link DockerDaemon} because the two are different promises to different callers: an agent
 * offers the engine's inventory and container actions to the console, while a build runner offers one thing -
 * turn a cloned workspace into a tagged image. Keeping the build here means no agent-side fake has to answer a
 * verb it never sends, and the runner can be tested with a two-line stub.
 *
 * @see <a href="docs/API.md">API contract</a>
 */
public interface DockerBuildDaemon {

    /**
     * Builds one image from a directory the runner already cloned: the engine reads the Dockerfile at
     * {@code dockerfile} inside {@code contextDir}, tags the result {@code imageTag}, and reports its own
     * progress lines until it finishes.
     *
     * <p>The context is a directory, not a tar: the build session's workspace is the repository checkout
     * (the build contract), so uploading a second copy would only duplicate what the clone
     * already wrote. {@code cancelled} is polled on every engine line, the same way a pull stops a download
     * the control plane gave up on.
     *
     * @return the image id the engine minted, which is the one fact a tag does not carry
     * @throws DockerUnavailableException when the engine is absent, refuses the build, fails it, or the build
     *     was cancelled or ran past {@code timeoutMillis}
     */
    String buildImage(
            Path contextDir,
            String dockerfile,
            String imageTag,
            long timeoutMillis,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled);

    /**
     * Pushes one tagged image to the registry its tag names, presenting the tenant's credential for exactly
     * that host. The credential is the opened envelope from the registry row and lives for this call only; the
     * engine receives it as an auth header, never as an argument or a file.
     *
     * @throws DockerUnavailableException when the engine refuses or fails the push, the credential is
     *     rejected, or the control plane cancelled it
     */
    void pushImage(
            String imageTag,
            String registryHost,
            DockerRegistryCredentials credentials,
            long timeoutMillis,
            Consumer<DockerDaemon.Progress> progress,
            BooleanSupplier cancelled);
}
