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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One repository a tenant may build from: either a git forge row (the original shape) or an SVN row added
 * later. The table kept its historical name and its git columns; an SVN row fills the {@code svn_*} set and
 * leaves the git set null, which the V91 shape CHECK holds on both dialects.
 *
 * <p>The credential is an envelope this application produced, exactly like the registry rows: the row has no
 * plaintext column, and {@code toString} is not printed anywhere because the sealed value already redacts
 * itself. The SVN secret uses the same envelope and the same cipher; there is no second key.
 */
public record GitRepository(
        UUID id,
        TenantId tenant,
        RepositoryKind kind,
        String url,
        String username,
        SealedSecret secret,
        String svnUrl,
        String svnUsername,
        SealedSecret svnSecret,
        String svnTrustAnchor,
        String svnDepth,
        String createdBy,
        Instant createdAt) {

    public static final int MAX_TRUST_ANCHOR_CHARS = 8_192;

    public GitRepository {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        if (svnTrustAnchor != null && svnTrustAnchor.length() > MAX_TRUST_ANCHOR_CHARS) {
            throw new IllegalArgumentException(
                    "an svn trust anchor is at most " + MAX_TRUST_ANCHOR_CHARS + " characters");
        }
        if (svnDepth != null
                && !Set.of("empty", "files", "immediates", "infinity").contains(svnDepth)) {
            throw new IllegalArgumentException("svn depth is empty, files, immediates or infinity");
        }
        if (kind == RepositoryKind.GIT) {
            requireText(url, "a git repository needs a url");
            requireText(username, "a git repository needs a username");
            Objects.requireNonNull(secret, "a git repository needs a sealed secret");
            if (svnUrl != null || svnUsername != null || svnSecret != null) {
                throw new IllegalArgumentException("a git repository does not carry svn fields");
            }
        } else {
            requireText(svnUrl, "an svn repository needs a url");
            requireText(svnUsername, "an svn repository needs a username");
            Objects.requireNonNull(svnSecret, "an svn repository needs a sealed secret");
            if (url != null || username != null || secret != null) {
                throw new IllegalArgumentException("an svn repository does not carry git fields");
            }
        }
    }

    /** The original git shape, kept for every existing row and test that has no kind to state. */
    public GitRepository(
            UUID id,
            TenantId tenant,
            String url,
            String username,
            SealedSecret secret,
            String createdBy,
            Instant createdAt) {
        this(id, tenant, RepositoryKind.GIT, url, username, secret, null, null, null, null, null, createdBy, createdAt);
    }

    /** An SVN row; the secret is the same envelope a git row uses. */
    public static GitRepository svn(
            UUID id,
            TenantId tenant,
            String svnUrl,
            String svnUsername,
            SealedSecret svnSecret,
            String svnTrustAnchor,
            String createdBy,
            Instant createdAt) {
        return svn(id, tenant, svnUrl, svnUsername, svnSecret, svnTrustAnchor, null, createdBy, createdAt);
    }

    /** The depth-carrying shape: the same SVN row plus its checkout depth (null means infinity). */
    public static GitRepository svn(
            UUID id,
            TenantId tenant,
            String svnUrl,
            String svnUsername,
            SealedSecret svnSecret,
            String svnTrustAnchor,
            String svnDepth,
            String createdBy,
            Instant createdAt) {
        return new GitRepository(
                id,
                tenant,
                RepositoryKind.SVN,
                null,
                null,
                null,
                svnUrl,
                svnUsername,
                svnSecret,
                svnTrustAnchor,
                svnDepth,
                createdBy,
                createdAt);
    }

    /** What an operator reads and what an audit target names, whichever protocol this row uses. */
    public String displayUrl() {
        return kind == RepositoryKind.GIT ? url : svnUrl;
    }

    public String displayUsername() {
        return kind == RepositoryKind.GIT ? username : svnUsername;
    }

    public SealedSecret displaySecret() {
        return kind == RepositoryKind.GIT ? secret : svnSecret;
    }

    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }
}
