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

import java.util.Objects;

/**
 * The SVN checks both jobs need: the URL is one the client can dial and carries no credential, the revision
 * is HEAD or a decimal number, and the credential is exactly one secret with a name beside it.
 *
 * <p>They live here rather than twice in the two records because the two records are the same trust boundary:
 * a build and a poll read the same repository row, so a rule that held in one and not the other would be a
 * hole the other one opens.
 */
final class SvnJobChecks {

    static final int MAX_URL_CHARS = 512;

    private SvnJobChecks() {}

    static void requireRepositoryUrl(String repositoryUrl) {
        Objects.requireNonNull(repositoryUrl, "repositoryUrl");
        requireBoundedRepositoryUrl(repositoryUrl);
        int schemeEnd = requireAllowedScheme(repositoryUrl);
        rejectCredentialsInAuthority(repositoryUrl, schemeEnd);
    }

    private static void requireBoundedRepositoryUrl(String repositoryUrl) {
        if (repositoryUrl.isBlank() || repositoryUrl.length() > MAX_URL_CHARS) {
            throw new IllegalArgumentException("repositoryUrl must be 1 to " + MAX_URL_CHARS + " characters");
        }
    }

    /** @return the index just past {@code ://}, where the authority of the URL begins */
    private static int requireAllowedScheme(String repositoryUrl) {
        if (!repositoryUrl.startsWith("http://")
                && !repositoryUrl.startsWith("https://")
                && !repositoryUrl.startsWith("svn://")
                && !repositoryUrl.startsWith("svn+ssh://")) {
            throw new IllegalArgumentException("repositoryUrl uses http, https, svn or svn+ssh");
        }
        return repositoryUrl.indexOf("://") + 3;
    }

    private static void rejectCredentialsInAuthority(String repositoryUrl, int schemeEnd) {
        if (repositoryUrl.startsWith("svn+ssh://")) {
            rejectSshCredentials(repositoryUrl, schemeEnd);
            return;
        }
        if (repositoryUrl.substring(schemeEnd).contains("@")) {
            throw new IllegalArgumentException(
                    "repositoryUrl does not carry credentials - the repository row is where a secret lives");
        }
    }

    private static void rejectSshCredentials(String repositoryUrl, int schemeEnd) {
        int at = repositoryUrl.indexOf('@');
        int slash = repositoryUrl.indexOf('/', schemeEnd);
        if (at >= 0
                && (slash < 0 || at < slash)
                && repositoryUrl.substring(schemeEnd, at).contains(":")) {
            throw new IllegalArgumentException(
                    "repositoryUrl does not carry credentials - the repository row is where a secret lives");
        }
    }

    static void requireRevision(String revision) {
        if (revision != null && !revision.isBlank() && !revision.matches("HEAD|[0-9]{1,18}")) {
            throw new IllegalArgumentException("revision is HEAD or a decimal SVN revision");
        }
    }

    /**
     * Exactly one of a password and a private key, and a username beside a password.
     *
     * @param subject the record in the caller's sentence: {@code build} or {@code poll}
     */
    static void requireOneSecret(String password, String privateKey, String username, String subject) {
        boolean hasPassword = password != null && !password.isEmpty();
        boolean hasKey = privateKey != null && !privateKey.isEmpty();
        if (hasPassword && hasKey) {
            throw new IllegalArgumentException(
                    "an svn " + subject + " carries one secret: a password or a private key");
        }
        if (hasPassword && username == null) {
            throw new IllegalArgumentException("an svn password needs a username");
        }
    }
}
