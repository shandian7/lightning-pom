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

/**
 * One SVN revision poll as the runner daemon receives it: a URL, the configuration's ref, the opened
 * credential and the row's optional trust anchor. There is no workspace and no command - the answer is one
 * revision number, or the platform reason the client could not read it.
 */
public record SvnInfoJob(
        String repositoryUrl,
        String revision,
        String username,
        String password,
        String privateKey,
        String trustAnchor,
        long timeoutMillis) {

    public static final long MIN_TIMEOUT_MILLIS = 1_000;
    public static final long MAX_TIMEOUT_MILLIS = 10L * 60 * 1000;
    public static final int MAX_URL_CHARS = 512;
    public static final int MAX_TRUST_ANCHOR_CHARS = 8_192;

    public SvnInfoJob {
        SvnJobChecks.requireRepositoryUrl(repositoryUrl);
        SvnJobChecks.requireRevision(revision);
        SvnJobChecks.requireOneSecret(password, privateKey, username, "poll");
        if (trustAnchor != null && trustAnchor.length() > MAX_TRUST_ANCHOR_CHARS) {
            throw new IllegalArgumentException(
                    "an svn trust anchor is at most " + MAX_TRUST_ANCHOR_CHARS + " characters");
        }
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be between " + MIN_TIMEOUT_MILLIS + " and "
                    + MAX_TIMEOUT_MILLIS + ", got " + timeoutMillis);
        }
    }

    public String effectiveRevision() {
        return revision == null || revision.isBlank() ? "HEAD" : revision;
    }

    @Override
    public String toString() {
        return "SvnInfoJob[url=" + repositoryUrl + ", revision=" + effectiveRevision() + ", credentials=redacted,"
                + " trustAnchor=" + (trustAnchor == null ? "none" : "configured") + "]";
    }
}
