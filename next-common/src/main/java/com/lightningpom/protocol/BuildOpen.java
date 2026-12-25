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

/**
 * Asks one runner to run one build: clone the repository at the branch, execute the command in the source
 * directory, and stream the output back as {@link BuildLogChunk} frames until one {@link BuildEnd}.
 *
 * <p>{@code configId} and {@code buildNo} name the workspace on the runner machine
 * ({@code build/<configId>/<buildNo>/source}); both become path segments, so the frame refuses anything that
 * is not a plain UUID and a positive number before a runner ever sees them. The control plane mints the
 * build number when it queues the build; the runner never invents one.
 *
 * <p>{@code auth} is absent for a public repository. When present it is opened from the repository row's
 * envelope on the control plane and travels like {@link DockerPullAuth}: one frame, redacted toString, never
 * the audit chain. The URL itself carries no credential - the row, not the URL, is where a secret lives.
 *
 * <p>{@code timeoutMillis} bounds the whole build (clone plus command), not the command alone: a build is a
 * long task and is not subject to the synchronous command channel's ten-minute ceiling. The ceiling here is
 * a day, the floor one second; the default a sender applies when the configuration names none is thirty
 * minutes.
 *
 * <p>{@code expectedCommit} is the commit the last successful run of this configuration built, sent only when
 * the configuration asks to skip unchanged heads. The runner compares it with the HEAD it just cloned and
 * answers {@link BuildEnd} with {@code skipped} instead of running the command; null means "build whatever
 * the branch points at", the only shape older callers used.
 *
 * <p>{@code artifactPaths} is what the configuration promised a release can collect: paths relative to the
 * cloned workspace. After a successful build the runner copies each file and packs each directory as a
 * {@code .tar.gz} into its artifact root, so this frame is what makes a later release possible. An empty list
 * is the shape older callers used and means "collect nothing".
 *
 * <p>{@code retentionDays} is how long the runner keeps this configuration's workspaces and artifacts.
 * Zero means "do not prune", the older shape; a real configuration always sends 1 to 365.
 */
public record BuildOpen(
        String requestId,
        String configId,
        long buildNo,
        String repositoryUrl,
        String branch,
        BuildAuth auth,
        String buildCommand,
        long timeoutMillis,
        String expectedCommit,
        List<String> artifactPaths,
        int retentionDays) {

    /** The shape every caller before the skip rule used: no expected commit, no artifacts, no pruning. */
    public BuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis) {
        this(requestId, configId, buildNo, repositoryUrl, branch, auth, buildCommand, timeoutMillis, null);
    }

    /** The skip shape without artifacts: a caller that skips but collects nothing. */
    public BuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis,
            String expectedCommit) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                branch,
                auth,
                buildCommand,
                timeoutMillis,
                expectedCommit,
                List.of(),
                0);
    }

    public static final long MIN_TIMEOUT_MILLIS = 1_000;
    public static final long MAX_TIMEOUT_MILLIS = 24L * 60 * 60 * 1000;
    public static final long DEFAULT_TIMEOUT_MILLIS = 30L * 60 * 1000;

    /** One SHA-1 or SHA-256 object name, lower case as git prints it. */
    public static final int MAX_COMMIT_CHARS = 64;

    /** The same ceiling the configuration takes: eight declared paths, each at most 256 characters. */
    public static final int MAX_ARTIFACTS = 8;

    public static final int MAX_ARTIFACT_PATH_CHARS = 256;

    /** The same ceiling the configuration takes for its retention window. */
    public static final int MAX_RETENTION_DAYS = 365;

    /** The same ceiling the repository row's url takes (GitUrls.MAX_CHARS). */
    public static final int MAX_URL_CHARS = 512;

    /** The same ceiling the configuration's branch takes (BuildConfig.MAX_BRANCH_CHARS). */
    public static final int MAX_BRANCH_CHARS = 128;

    /** The same ceiling the script body and the build command take (BuildConfig.MAX_COMMAND_CHARS). */
    public static final int MAX_COMMAND_CHARS = 65_536;

    public BuildOpen {
        BuildOpenValidation.requestId(requestId);
        BuildOpenValidation.configId(configId);
        BuildOpenValidation.buildNo(buildNo);
        BuildOpenValidation.gitRepositoryUrl(repositoryUrl);
        BuildOpenValidation.gitBranch(branch);
        BuildOpenValidation.command(buildCommand, MAX_COMMAND_CHARS);
        BuildOpenValidation.timeout(timeoutMillis, MIN_TIMEOUT_MILLIS, MAX_TIMEOUT_MILLIS);
        BuildOpenValidation.expectedCommit(expectedCommit);
        artifactPaths = artifacts(artifactPaths);
        retentionDays = retention(retentionDays);
    }

    /** The one spelling a git object name has on the wire: 40 or 64 lower-case hex characters. */
    static boolean isCommit(String value) {
        return value.matches("[0-9a-f]{40}|[0-9a-f]{64}");
    }

    /**
     * The artifact list every caller shares, shell and container alike: relative, traversal-free paths, no
     * more than eight. Empty is the older shape, not a configuration a real build sends.
     */
    static List<String> artifacts(List<String> paths) {
        if (paths == null) {
            throw new IllegalArgumentException("artifactPaths must be a list, empty when there are none");
        }
        if (paths.size() > MAX_ARTIFACTS) {
            throw new IllegalArgumentException("at most " + MAX_ARTIFACTS + " artifact paths, got " + paths.size());
        }
        for (String path : paths) {
            if (path == null
                    || path.isEmpty()
                    || path.length() > MAX_ARTIFACT_PATH_CHARS
                    || path.startsWith("/")
                    || path.contains("..")
                    || !path.matches("[A-Za-z0-9][A-Za-z0-9._/-]*")) {
                throw new IllegalArgumentException("an artifact path is relative, traversal-free and at most "
                        + MAX_ARTIFACT_PATH_CHARS + " characters, got '" + path + "'");
            }
        }
        return List.copyOf(paths);
    }

    /** Zero is the older shape; a real configuration sends the 1..365 it stored. */
    static int retention(int days) {
        if (days != 0 && (days < 1 || days > MAX_RETENTION_DAYS)) {
            throw new IllegalArgumentException(
                    "retentionDays is 0 (do not prune) or between 1 and " + MAX_RETENTION_DAYS + ", got " + days);
        }
        return days;
    }
}
