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
import java.util.Set;

/**
 * One SVN build as the runner daemon receives it: the URL, an optional pinned revision, the opened
 * credential and the same command/artifact contract a git build uses.
 *
 * <p>The frame already validated these values; this record validates them again before they become a process
 * argument vector and a workspace path. The credential is redacted from {@code toString} and reaches the svn
 * client through its own environment/stdin, never through a log line.
 */
public record SvnBuildJob(
        String configId,
        long buildNo,
        String repositoryUrl,
        String revision,
        String username,
        String password,
        String privateKey,
        String command,
        long timeoutMillis,
        String expectedRevision,
        List<String> artifactPaths,
        int retentionDays,
        String depth,
        String trustAnchor) {

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    public static final long MIN_TIMEOUT_MILLIS = 1_000;
    public static final long MAX_TIMEOUT_MILLIS = 24L * 60 * 60 * 1000;
    public static final int MAX_URL_CHARS = 512;
    public static final int MAX_COMMAND_CHARS = 65_536;
    public static final int MAX_ARTIFACTS = 8;
    public static final int MAX_ARTIFACT_PATH_CHARS = 256;
    public static final int MAX_RETENTION_DAYS = 365;
    public static final int MAX_TRUST_ANCHOR_CHARS = 8_192;

    public SvnBuildJob {
        Objects.requireNonNull(configId, "configId");
        if (!configId.matches(UUID_SHAPE) || buildNo < 1) {
            throw new IllegalArgumentException("the workspace names are not a UUID and a positive number");
        }
        SvnJobChecks.requireRepositoryUrl(repositoryUrl);
        SvnJobChecks.requireRevision(revision);
        SvnJobChecks.requireOneSecret(password, privateKey, username, "build");
        Objects.requireNonNull(command, "command");
        if (command.isBlank() || command.length() > MAX_COMMAND_CHARS) {
            throw new IllegalArgumentException("command must be 1 to " + MAX_COMMAND_CHARS + " characters");
        }
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException(
                    "timeoutMillis must be between " + MIN_TIMEOUT_MILLIS + " and " + MAX_TIMEOUT_MILLIS);
        }
        if (artifactPaths == null || artifactPaths.size() > MAX_ARTIFACTS) {
            throw new IllegalArgumentException("at most " + MAX_ARTIFACTS + " artifact paths");
        }
        for (String path : artifactPaths) {
            if (path == null
                    || path.isEmpty()
                    || path.length() > MAX_ARTIFACT_PATH_CHARS
                    || path.startsWith("/")
                    || path.contains("..")
                    || !path.matches("[A-Za-z0-9][A-Za-z0-9._/-]*")) {
                throw new IllegalArgumentException("an artifact path is relative and traversal-free");
            }
        }
        if (retentionDays != 0 && (retentionDays < 1 || retentionDays > MAX_RETENTION_DAYS)) {
            throw new IllegalArgumentException("retentionDays is 0 or 1 to " + MAX_RETENTION_DAYS);
        }
        if (depth != null && !Set.of("empty", "files", "immediates", "infinity").contains(depth)) {
            throw new IllegalArgumentException("depth is empty, files, immediates or infinity");
        }
        if (trustAnchor != null && trustAnchor.length() > MAX_TRUST_ANCHOR_CHARS) {
            throw new IllegalArgumentException(
                    "an svn trust anchor is at most " + MAX_TRUST_ANCHOR_CHARS + " characters");
        }
        artifactPaths = List.copyOf(artifactPaths);
    }

    /** The older shape: the same job without a certificate trust anchor. */
    public SvnBuildJob(
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            String username,
            String password,
            String privateKey,
            String command,
            long timeoutMillis,
            String expectedRevision,
            List<String> artifactPaths,
            int retentionDays,
            String depth) {
        this(
                configId,
                buildNo,
                repositoryUrl,
                revision,
                username,
                password,
                privateKey,
                command,
                timeoutMillis,
                expectedRevision,
                artifactPaths,
                retentionDays,
                depth,
                null);
    }

    /** The pre-skip shape: no expected revision, no artifacts, no pruning. */
    public SvnBuildJob(
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            String username,
            String password,
            String privateKey,
            String command,
            long timeoutMillis) {
        this(
                configId,
                buildNo,
                repositoryUrl,
                revision,
                username,
                password,
                privateKey,
                command,
                timeoutMillis,
                null,
                List.of(),
                0,
                null);
    }

    /** The pre-depth shape: an expected revision and the artifact window, null depth. */
    public SvnBuildJob(
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            String username,
            String password,
            String privateKey,
            String command,
            long timeoutMillis,
            String expectedRevision,
            List<String> artifactPaths,
            int retentionDays) {
        this(
                configId,
                buildNo,
                repositoryUrl,
                revision,
                username,
                password,
                privateKey,
                command,
                timeoutMillis,
                expectedRevision,
                artifactPaths,
                retentionDays,
                null);
    }

    public String effectiveRevision() {
        return revision == null || revision.isBlank() ? "HEAD" : revision;
    }

    @Override
    public String toString() {
        return "SvnBuildJob[configId=" + configId + ", buildNo=" + buildNo + ", url=" + repositoryUrl + ", revision="
                + effectiveRevision() + ", credentials=redacted, trustAnchor="
                + (trustAnchor == null ? "none" : "configured") + "]";
    }
}
