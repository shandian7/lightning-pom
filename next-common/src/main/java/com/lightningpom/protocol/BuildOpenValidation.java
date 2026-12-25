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

import java.util.Objects;
import java.util.Set;

/**
 * The validation the build-open frames share: the request identity, the repository URL shapes, the branch,
 * command, timeout and artifact ceilings.
 *
 * <p>Extracted from {@link BuildOpen}, {@link DockerBuildOpen}, {@link SvnBuildOpen} and
 * {@link SvnInfoRequest} so one rule has one spelling. The messages and the order of checks are unchanged:
 * the frames are a wire contract, and a caller sees the same rejection for the same input. Only the fields
 * that are genuinely per-frame (a Dockerfile, an image tag, a SVN revision, a push credential) stay with
 * their record.
 */
final class BuildOpenValidation {

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final String GIT_REF_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";
    private static final Set<String> SVN_SCHEMES = Set.of("http://", "https://", "svn://", "svn+ssh://");

    private BuildOpenValidation() {}

    static void requestId(String value) {
        Objects.requireNonNull(value, "requestId");
        if (value.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(value, "requestId");
    }

    static void configId(String value) {
        Objects.requireNonNull(value, "configId");
        if (!value.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException("configId must be a UUID, got " + value);
        }
    }

    static void buildNo(long value) {
        if (value < 1) {
            throw new IllegalArgumentException("buildNo must be at least 1, got " + value);
        }
    }

    static void gitRepositoryUrl(String value) {
        requireUrl(value, BuildOpen.MAX_URL_CHARS);
        if (!value.startsWith("https://")
                && !value.startsWith("ssh://")
                && !value.matches("[A-Za-z0-9._-]+@[A-Za-z0-9.-]+:\\S+")) {
            throw new IllegalArgumentException(
                    "repositoryUrl is an https URL or an ssh spelling (ssh:// or git@host:path)");
        }
        if (value.startsWith("https://") && authorityOf(value).contains("@")) {
            // The row's own validation refuses this; the frame refuses it again rather than trust the
            // sender, because a credential in the URL would reach git as an argument and `ps`.
            throw new IllegalArgumentException(
                    "repositoryUrl does not carry credentials - the repository row is where a secret lives");
        }
    }

    static void svnRepositoryUrl(String value, int maxChars) {
        requireUrl(value, maxChars);
        int schemeEnd = value.indexOf("://");
        if (schemeEnd < 0) {
            throw new IllegalArgumentException("repositoryUrl uses http, https, svn or svn+ssh");
        }
        String scheme = value.substring(0, schemeEnd + 3);
        if (!SVN_SCHEMES.contains(scheme)) {
            throw new IllegalArgumentException("repositoryUrl uses http, https, svn or svn+ssh");
        }
        if (!scheme.equals("svn+ssh://") && value.substring(scheme.length()).contains("@")) {
            throw new IllegalArgumentException(
                    "repositoryUrl does not carry credentials - the repository row is where a secret lives");
        }
        if (scheme.equals("svn+ssh://")) {
            int at = value.indexOf('@');
            int slash = value.indexOf('/', scheme.length());
            if (at >= 0
                    && (slash < 0 || at < slash)
                    && value.substring(scheme.length(), at).contains(":")) {
                throw new IllegalArgumentException(
                        "repositoryUrl does not carry credentials - the repository row is where a secret lives");
            }
        }
    }

    static void gitBranch(String value) {
        Objects.requireNonNull(value, "branch");
        if (value.isEmpty() || value.length() > BuildOpen.MAX_BRANCH_CHARS || !value.matches(GIT_REF_CHARS)) {
            throw new IllegalArgumentException(
                    "branch must be 1 to " + BuildOpen.MAX_BRANCH_CHARS + " reference characters, got " + value);
        }
    }

    static void command(String value, int maxChars) {
        Objects.requireNonNull(value, "buildCommand");
        if (value.isBlank() || value.length() > maxChars) {
            throw new IllegalArgumentException("buildCommand must be 1 to " + maxChars + " characters");
        }
    }

    static void timeout(long value, long min, long max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(
                    "timeoutMillis must be between " + min + " and " + max + ", got " + value);
        }
    }

    static void expectedCommit(String value) {
        if (value != null && !BuildOpen.isCommit(value)) {
            throw new IllegalArgumentException(
                    "expectedCommit is a lower-case SHA-1 or SHA-256 object name, got '" + value + "'");
        }
    }

    static void svnRevision(String value) {
        if (value != null && !value.isBlank() && !value.matches("HEAD|[0-9]{1,18}")) {
            throw new IllegalArgumentException("revision is HEAD or a decimal SVN revision");
        }
    }

    static void svnExpectedRevision(String value) {
        if (value != null && !value.matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException("expectedRevision is a decimal SVN revision");
        }
    }

    static void svnDepth(String value) {
        if (value != null && !Set.of("empty", "files", "immediates", "infinity").contains(value)) {
            throw new IllegalArgumentException("depth is empty, files, immediates or infinity");
        }
    }

    static void trustAnchor(String value, int maxChars) {
        if (value != null) {
            if (value.length() > maxChars) {
                throw new IllegalArgumentException("trustAnchor is at most " + maxChars + " characters");
            }
            WireText.requireWellFormed(value, "trustAnchor");
        }
    }

    /** The part between {@code https://} and the first slash: user info would live here, a path may not. */
    private static String authorityOf(String url) {
        int start = "https://".length();
        int slash = url.indexOf('/', start);
        return slash < 0 ? url.substring(start) : url.substring(start, slash);
    }

    private static void requireUrl(String value, int maxChars) {
        Objects.requireNonNull(value, "repositoryUrl");
        if (value.isBlank() || value.length() > maxChars) {
            throw new IllegalArgumentException("repositoryUrl must be 1 to " + maxChars + " characters");
        }
        WireText.requireNoControl(value, "repositoryUrl");
    }
}
