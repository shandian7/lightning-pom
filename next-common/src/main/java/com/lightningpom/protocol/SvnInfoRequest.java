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

/**
 * Asks one runner for the revision an SVN URL currently answers.
 *
 * <p>It is the cron poll's whole request: no workspace, no command, no artifacts. The control plane
 * compares the answer with the revision the last successful run built and starts an SVN build only when the
 * repository moved, so a timer that fires every few minutes does not leave a build run - or a checkout - behind
 * on every tick.
 *
 * <p>The revision is the configuration's own ref: null/{@code HEAD} asks for the repository head, a decimal
 * revision asks what that pinned revision resolves to. The credential is the repository row's opened envelope,
 * exactly as {@link SvnBuildOpen#auth()} carries it, and {@code trustAnchor} is the row's PEM anchor the client
 * needs for an https server the system trusts only through that file.
 */
public record SvnInfoRequest(
        String requestId,
        String repositoryUrl,
        String revision,
        BuildAuth auth,
        String trustAnchor,
        long timeoutMillis) {

    public static final long MIN_TIMEOUT_MILLIS = 1_000;
    public static final long MAX_TIMEOUT_MILLIS = 10L * 60 * 1000;
    /** A poll is one round trip; ten seconds keeps a dead repository from stalling the whole cron scan. */
    public static final long DEFAULT_TIMEOUT_MILLIS = 10L * 1000;

    public static final int MAX_URL_CHARS = 512;
    public static final int MAX_TRUST_ANCHOR_CHARS = 8_192;

    public SvnInfoRequest {
        BuildOpenValidation.requestId(requestId);
        BuildOpenValidation.svnRepositoryUrl(repositoryUrl, MAX_URL_CHARS);
        BuildOpenValidation.svnRevision(revision);
        BuildOpenValidation.trustAnchor(trustAnchor, MAX_TRUST_ANCHOR_CHARS);
        BuildOpenValidation.timeout(timeoutMillis, MIN_TIMEOUT_MILLIS, MAX_TIMEOUT_MILLIS);
    }

    /** The usual poll: the repository head, the row's credential and its trust anchor. */
    public SvnInfoRequest(String requestId, String repositoryUrl, BuildAuth auth, String trustAnchor) {
        this(requestId, repositoryUrl, null, auth, trustAnchor, DEFAULT_TIMEOUT_MILLIS);
    }

    @Override
    public String toString() {
        return "SvnInfoRequest[requestId=" + requestId + ", url=" + repositoryUrl + ", revision="
                + (revision == null ? "HEAD" : revision) + ", auth=" + auth + ", trustAnchor="
                + (trustAnchor == null ? "none" : "configured") + "]";
    }
}
