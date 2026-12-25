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
package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/**
 * Asks one runner to build a container image from the repository it just cloned: the build context is the
 * same workspace {@link BuildOpen} uses, so a Dockerfile is a file in the repository rather than a tar the
 * control plane uploads (the build contract).
 *
 * <p>The frame is a sibling of {@link BuildOpen}, not an extension of it: a shell build has no Dockerfile and
 * an image build has no command, and one record with two nullable halves would let a sender put both in one
 * frame. The two frames share the request id space, the chunk stream and the one {@link BuildEnd}, so a
 * runner answers either with the same two frame types afterwards.
 *
 * <p>{@code dockerfile} is relative to the workspace and traversal-free - the runner joins it to the source
 * directory, so an absolute path or a {@code ..} segment would name a file the operator did not review.
 * {@code imageTag} is a Docker reference (lowercase repository, optional tag); the runner tags the image with
 * exactly this and nothing else, because the tag is what a later push or deploy names.
 *
 * <p>{@code expectedCommit} is the sibling of the shell frame's field: when the configuration asks to skip an
 * unchanged branch head, the runner compares it with the clone's HEAD and answers {@code skipped} without
 * calling the engine. A skipped container build also pushes nothing, which is the point of the option.
 *
 * <p>{@code artifactPaths} and {@code retentionDays} are the shell frame's fields for the same reasons: what a
 * release may collect from the workspace afterwards, and how long the runner keeps this configuration's
 * workspaces and artifacts.
 */
public record DockerBuildOpen(
        String requestId,
        String configId,
        long buildNo,
        String repositoryUrl,
        String branch,
        BuildAuth auth,
        String dockerfile,
        String imageTag,
        long timeoutMillis,
        String pushRegistryHost,
        DockerPullAuth pushAuth,
        String expectedCommit,
        List<String> artifactPaths,
        int retentionDays) {

    /** A build that stops at the tag: the shape every older caller used. */
    public DockerBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String dockerfile,
            String imageTag,
            long timeoutMillis) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                branch,
                auth,
                dockerfile,
                imageTag,
                timeoutMillis,
                null,
                null,
                null,
                List.of(),
                0);
    }

    /** A push with no skip rule. */
    public DockerBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String dockerfile,
            String imageTag,
            long timeoutMillis,
            String pushRegistryHost,
            DockerPullAuth pushAuth) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                branch,
                auth,
                dockerfile,
                imageTag,
                timeoutMillis,
                pushRegistryHost,
                pushAuth,
                null);
    }

    /** The skip shape without artifacts: a caller that skips but collects nothing. */
    public DockerBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String dockerfile,
            String imageTag,
            long timeoutMillis,
            String pushRegistryHost,
            DockerPullAuth pushAuth,
            String expectedCommit) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                branch,
                auth,
                dockerfile,
                imageTag,
                timeoutMillis,
                pushRegistryHost,
                pushAuth,
                expectedCommit,
                List.of(),
                0);
    }

    /** The same ceilings the sibling frame takes; one build is one build whichever way it runs. */
    public static final long MIN_TIMEOUT_MILLIS = BuildOpen.MIN_TIMEOUT_MILLIS;

    public static final long MAX_TIMEOUT_MILLIS = BuildOpen.MAX_TIMEOUT_MILLIS;
    public static final long DEFAULT_TIMEOUT_MILLIS = BuildOpen.DEFAULT_TIMEOUT_MILLIS;
    public static final int MAX_URL_CHARS = BuildOpen.MAX_URL_CHARS;
    public static final int MAX_BRANCH_CHARS = BuildOpen.MAX_BRANCH_CHARS;

    /** A Dockerfile path is short by nature; the ceiling matches the configuration's artifact paths. */
    public static final int MAX_DOCKERFILE_CHARS = 256;

    /** The same ceiling a Docker reference takes on the registry side. */
    public static final int MAX_IMAGE_TAG_CHARS = 255;

    private static final String PATH_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";

    /**
     * A repository path in lower case, optionally followed by one tag: {@code team/app}, {@code team/app:1.2}.
     * Digests are refused because a tag is what the runner can produce without asking a registry, and the
     * control plane does not want a value it cannot verify.
     */
    private static final String IMAGE_TAG_SHAPE =
            "[a-z0-9]+([._-][a-z0-9]+)*(/[a-z0-9]+([._-][a-z0-9]+)*)*(:[A-Za-z0-9_][A-Za-z0-9._-]{0,127})?";

    public DockerBuildOpen {
        BuildOpenValidation.requestId(requestId);
        BuildOpenValidation.configId(configId);
        BuildOpenValidation.buildNo(buildNo);
        BuildOpenValidation.gitRepositoryUrl(repositoryUrl);
        BuildOpenValidation.gitBranch(branch);
        Objects.requireNonNull(dockerfile, "dockerfile");
        if (dockerfile.isEmpty()
                || dockerfile.length() > MAX_DOCKERFILE_CHARS
                || dockerfile.startsWith("/")
                || dockerfile.contains("..")
                || !dockerfile.matches(PATH_CHARS + "(/" + PATH_CHARS + ")*")) {
            throw new IllegalArgumentException(
                    "dockerfile is a relative, traversal-free path within the workspace, got " + dockerfile);
        }
        Objects.requireNonNull(imageTag, "imageTag");
        if (imageTag.isEmpty() || imageTag.length() > MAX_IMAGE_TAG_CHARS || !imageTag.matches(IMAGE_TAG_SHAPE)) {
            throw new IllegalArgumentException(
                    "imageTag is a lower-case Docker reference with an optional tag, got " + imageTag);
        }
        if ((pushRegistryHost == null) != (pushAuth == null)) {
            throw new IllegalArgumentException("a push carries both a registry host and its credential, or neither");
        }
        if (pushRegistryHost != null) {
            if (pushRegistryHost.isBlank() || pushRegistryHost.length() > 255) {
                throw new IllegalArgumentException("pushRegistryHost must be 1 to 255 characters");
            }
            WireText.requireNoControl(pushRegistryHost, "pushRegistryHost");
            if (!pushRegistryHost.matches("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?")) {
                throw new IllegalArgumentException(
                        "pushRegistryHost is a host name or address with an optional port, got " + pushRegistryHost);
            }
        }
        BuildOpenValidation.timeout(timeoutMillis, MIN_TIMEOUT_MILLIS, MAX_TIMEOUT_MILLIS);
        BuildOpenValidation.expectedCommit(expectedCommit);
        artifactPaths = BuildOpen.artifacts(artifactPaths);
        retentionDays = BuildOpen.retention(retentionDays);
    }
}
