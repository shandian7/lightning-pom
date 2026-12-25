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
package com.lightningpom.core.build;

import java.util.List;
import java.util.Objects;

/**
 * One build as the runner's daemon receives it: what to clone, what to run, and where the workspace lives.
 *
 * <p>The credential fields are the opened envelope, null for a public repository; exactly one of password
 * and privateKey is present when the username is. They reach the system git through a temporary helper,
 * never through the URL or an argument vector, and this record's {@code toString} is redacted for the same
 * reason the frame's is.
 *
 * <p>{@code configId} and {@code buildNo} were validated as a UUID and a positive number by the frame before
 * this record existed; the daemon turns them into the workspace path {@code <root>/<configId>/<buildNo>/source}
 * and refuses anything else again rather than trust the wire.
 *
 * <p>{@code expectedCommit} is the branch head the last successful run built, or null when the configuration
 * always builds. The daemon compares it with the HEAD it just cloned and skips the work when they are equal.
 *
 * <p>{@code artifactPaths} is what a later release may collect from the workspace, and {@code retentionDays}
 * is how long the runner keeps this configuration's workspaces and artifacts. Empty and zero are the older
 * shape: collect nothing, prune nothing.
 */
public record BuildJob(
        String configId,
        long buildNo,
        String repositoryUrl,
        String branch,
        String username,
        String password,
        String privateKey,
        String command,
        DockerBuild docker,
        long timeoutMillis,
        String expectedCommit,
        List<String> artifactPaths,
        int retentionDays) {

    /**
     * The container half of a build: which Dockerfile in the cloned workspace to read, and the tag the image
     * is given. Both were validated by the frame and are validated again here - the daemon joins the
     * Dockerfile path to the source directory, so a traversal is not a formatting quirk.
     */
    public record DockerBuild(
            String dockerfile, String imageTag, String pushRegistryHost, String pushUsername, String pushSecret) {

        private static final String PATH_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";

        /** A build with no push. */
        public DockerBuild(String dockerfile, String imageTag) {
            this(dockerfile, imageTag, null, null, null);
        }

        public DockerBuild {
            Objects.requireNonNull(dockerfile, "dockerfile");
            Objects.requireNonNull(imageTag, "imageTag");
            boolean host = pushRegistryHost != null && !pushRegistryHost.isBlank();
            boolean user = pushUsername != null && !pushUsername.isBlank();
            boolean secret = pushSecret != null && !pushSecret.isEmpty();
            if (host != (user && secret)) {
                throw new IllegalArgumentException("a push names a registry and one credential, or neither");
            }
            if (dockerfile.isEmpty()
                    || dockerfile.startsWith("/")
                    || dockerfile.contains("..")
                    || !dockerfile.matches(PATH_CHARS + "(/" + PATH_CHARS + ")*")) {
                throw new IllegalArgumentException("dockerfile is a relative path within the workspace");
            }
            if (imageTag.isBlank()) {
                throw new IllegalArgumentException("an image tag is required");
            }
        }

        @Override
        public String toString() {
            return "DockerBuild[dockerfile=" + dockerfile + ", imageTag=" + imageTag + ", push="
                    + (pushRegistryHost == null ? "none" : pushRegistryHost) + ", credentials=redacted]";
        }
    }

    /** A shell build, kept so its callers and witnesses read unchanged. */
    public BuildJob(
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            String username,
            String password,
            String privateKey,
            String command,
            long timeoutMillis) {
        this(configId, buildNo, repositoryUrl, branch, username, password, privateKey, command, null, timeoutMillis);
    }

    /** The shell shape plus the skip rule: no Dockerfile, and the commit the last success built. */
    public BuildJob(
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            String username,
            String password,
            String privateKey,
            String command,
            long timeoutMillis,
            String expectedCommit) {
        this(
                configId,
                buildNo,
                repositoryUrl,
                branch,
                username,
                password,
                privateKey,
                command,
                null,
                timeoutMillis,
                expectedCommit);
    }

    /** The shell shape with the skip rule and the artifact window: no Dockerfile to repeat. */
    public BuildJob(
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            String username,
            String password,
            String privateKey,
            String command,
            long timeoutMillis,
            String expectedCommit,
            List<String> artifactPaths,
            int retentionDays) {
        this(
                configId,
                buildNo,
                repositoryUrl,
                branch,
                username,
                password,
                privateKey,
                command,
                null,
                timeoutMillis,
                expectedCommit,
                artifactPaths,
                retentionDays);
    }

    /** The container shape with the engine half and no skip rule. */
    public BuildJob(
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            String username,
            String password,
            String privateKey,
            String command,
            DockerBuild docker,
            long timeoutMillis) {
        this(
                configId,
                buildNo,
                repositoryUrl,
                branch,
                username,
                password,
                privateKey,
                command,
                docker,
                timeoutMillis,
                null);
    }

    /** The older shape: a skip rule but no artifact collection and no pruning. */
    public BuildJob(
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            String username,
            String password,
            String privateKey,
            String command,
            DockerBuild docker,
            long timeoutMillis,
            String expectedCommit) {
        this(
                configId,
                buildNo,
                repositoryUrl,
                branch,
                username,
                password,
                privateKey,
                command,
                docker,
                timeoutMillis,
                expectedCommit,
                List.of(),
                0);
    }

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    public BuildJob {
        Objects.requireNonNull(configId, "configId");
        if (!configId.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException("configId must be a UUID, got " + configId);
        }
        if (buildNo < 1) {
            throw new IllegalArgumentException("buildNo must be at least 1, got " + buildNo);
        }
        Objects.requireNonNull(repositoryUrl, "repositoryUrl");
        Objects.requireNonNull(branch, "branch");
        if (docker == null) {
            Objects.requireNonNull(command, "command");
        }
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("timeoutMillis must be positive, got " + timeoutMillis);
        }
        boolean hasPassword = password != null && !password.isEmpty();
        boolean hasKey = privateKey != null && !privateKey.isEmpty();
        if (hasPassword && hasKey) {
            throw new IllegalArgumentException("a build job carries one secret, not both");
        }
        if ((hasPassword || hasKey) && (username == null || username.isBlank())) {
            throw new IllegalArgumentException("a secret needs a username");
        }
        if (expectedCommit != null && !expectedCommit.matches(BuildContract.COMMIT_SHAPE)) {
            throw new IllegalArgumentException(
                    "expectedCommit is a lower-case SHA-1 or SHA-256 object name, got '" + expectedCommit + "'");
        }
        Objects.requireNonNull(artifactPaths, "artifactPaths");
        if (artifactPaths.size() > BuildContract.MAX_ARTIFACT_PATHS) {
            throw new IllegalArgumentException(
                    "at most " + BuildContract.MAX_ARTIFACT_PATHS + " artifact paths, got " + artifactPaths.size());
        }
        for (String path : artifactPaths) {
            if (path == null
                    || path.isEmpty()
                    || path.length() > BuildContract.MAX_ARTIFACT_PATH_CHARS
                    || path.startsWith("/")
                    || path.contains("..")
                    || !path.matches("[A-Za-z0-9][A-Za-z0-9._/-]*")) {
                throw new IllegalArgumentException(
                        "an artifact path is relative and traversal-free, got '" + path + "'");
            }
        }
        artifactPaths = List.copyOf(artifactPaths);
        if (retentionDays != 0 && (retentionDays < 1 || retentionDays > BuildContract.MAX_RETENTION_DAYS)) {
            throw new IllegalArgumentException("retentionDays is 0 (do not prune) or between 1 and "
                    + BuildContract.MAX_RETENTION_DAYS + ", got " + retentionDays);
        }
    }

    @Override
    public String toString() {
        return "BuildJob[configId=" + configId + ", buildNo=" + buildNo + ", url=" + repositoryUrl + ", branch="
                + branch + ", credentials=redacted]";
    }
}
