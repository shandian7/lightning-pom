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
 * Asks one runner to check out an SVN repository and run one build command.
 *
 * <p>It is a sibling of {@link BuildOpen}, not a field on it: the clone step is different enough that the
 * revision and the svn URL are the payload, while the output stream and the single end frame stay the same.
 * The runner advertises {@code build.svn} only when its system svn client answered; the control plane checks
 * that capability before sending this frame.
 *
 * <p>{@code revision} is null or {@code HEAD} for the repository head, or a decimal revision to pin the
 * checkout. Later revisions added the stored {@code source_revision} and the sub-path/depth rules; this frame already
 * carries the revision so the CLI adapter can be exercised without a second protocol change.
 *
 * <p>The credential is the repository row's opened envelope, exactly as {@link BuildOpen#auth()} carries a
 * git credential: one frame, redacted toString, never the audit chain. The URL carries no credential.
 */
public record SvnBuildOpen(
        String requestId,
        String configId,
        long buildNo,
        String repositoryUrl,
        String revision,
        BuildAuth auth,
        String buildCommand,
        long timeoutMillis,
        List<String> artifactPaths,
        int retentionDays,
        String expectedRevision,
        String depth,
        String trustAnchor) {

    public static final long MIN_TIMEOUT_MILLIS = 1_000;
    public static final long MAX_TIMEOUT_MILLIS = 24L * 60 * 60 * 1000;
    public static final long DEFAULT_TIMEOUT_MILLIS = 30L * 60 * 1000;

    public static final int MAX_URL_CHARS = 512;
    public static final int MAX_REVISION_CHARS = 20;
    public static final int MAX_COMMAND_CHARS = 65_536;
    public static final int MAX_ARTIFACTS = 8;
    public static final int MAX_ARTIFACT_PATH_CHARS = 256;
    public static final int MAX_RETENTION_DAYS = 365;
    public static final int MAX_TRUST_ANCHOR_CHARS = 8_192;

    public SvnBuildOpen {
        BuildOpenValidation.requestId(requestId);
        BuildOpenValidation.configId(configId);
        BuildOpenValidation.buildNo(buildNo);
        BuildOpenValidation.svnRepositoryUrl(repositoryUrl, MAX_URL_CHARS);
        BuildOpenValidation.svnRevision(revision);
        BuildOpenValidation.svnExpectedRevision(expectedRevision);
        BuildOpenValidation.svnDepth(depth);
        BuildOpenValidation.trustAnchor(trustAnchor, MAX_TRUST_ANCHOR_CHARS);
        BuildOpenValidation.command(buildCommand, MAX_COMMAND_CHARS);
        BuildOpenValidation.timeout(timeoutMillis, MIN_TIMEOUT_MILLIS, MAX_TIMEOUT_MILLIS);
        artifactPaths = artifacts(artifactPaths);
        retentionDays = retention(retentionDays);
    }

    /** The older shape: the same build without a certificate trust anchor. */
    public SvnBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis,
            List<String> artifactPaths,
            int retentionDays,
            String expectedRevision,
            String depth) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                revision,
                auth,
                buildCommand,
                timeoutMillis,
                artifactPaths,
                retentionDays,
                expectedRevision,
                depth,
                null);
    }

    /** The minimal shape a test or a first caller uses: no artifacts, no pruning, no skip. */
    public SvnBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                revision,
                auth,
                buildCommand,
                timeoutMillis,
                List.of(),
                0,
                null,
                null);
    }

    /** The older shape: no expected revision. */
    public SvnBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis,
            List<String> artifactPaths,
            int retentionDays) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                revision,
                auth,
                buildCommand,
                timeoutMillis,
                artifactPaths,
                retentionDays,
                null,
                null);
    }

    /** The shape with an expected revision but no depth override. */
    public SvnBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis,
            List<String> artifactPaths,
            int retentionDays,
            String expectedRevision) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                revision,
                auth,
                buildCommand,
                timeoutMillis,
                artifactPaths,
                retentionDays,
                expectedRevision,
                null);
    }

    static List<String> artifacts(List<String> paths) {
        return BuildOpen.artifacts(paths);
    }

    static int retention(int days) {
        return BuildOpen.retention(days);
    }

    @Override
    public String toString() {
        return "SvnBuildOpen[requestId=" + requestId + ", configId=" + configId + ", buildNo=" + buildNo + ", url="
                + repositoryUrl + ", revision=" + (revision == null ? "HEAD" : revision) + ", auth=" + auth
                + ", trustAnchor=" + (trustAnchor == null ? "none" : "configured") + "]";
    }
}
