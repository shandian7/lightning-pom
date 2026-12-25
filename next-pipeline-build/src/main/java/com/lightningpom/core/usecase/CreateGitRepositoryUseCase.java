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
package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.build.GitUrls;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.build.SvnUrls;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Records one git repository and seals its credential.
 *
 * <p>Owners only: the row is a credential, and the operator who may trigger a build with it is not
 * necessarily the operator who may add one. The secrets never enter the chain or the answer - the detail
 * names the url and the username, which are what an operator reads to tell two rows apart.
 *
 * <p>Row and event commit together, in one unit of work. Both sides are local database writes, so unlike the
 * dispatch and file paths there is no external side effect a rollback would leave behind - there is no audit
 * gap here to count, only an atomicy to keep: the row can never exist without its chain row, and the chain
 * can never name a row that was never committed.
 */
public final class CreateGitRepositoryUseCase {

    public static final Action ACTION = Action.MANAGE_BUILD_REPOSITORY;

    public static final String VERB = "build.repository.create";

    private final GitRepositoryStore repositories;
    private final GitRepositoryCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateGitRepositoryUseCase(
            GitRepositoryStore repositories, GitRepositoryCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.repositories = repositories;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    /** The original git create; every existing caller states no kind and gets GIT. */
    public GitRepository create(
            Principal caller,
            TenantId tenant,
            String url,
            String username,
            String password,
            String privateKey,
            Instant now) {
        return create(caller, tenant, "GIT", url, username, password, privateKey, null, null, null, null, now);
    }

    /**
     * One create for both protocols. The unknown kind is refused here, not guessed; a row that names GIT
     * cannot carry svn fields and an svn row cannot carry git fields, so there is only one place a credential
     * can be written and only one set of columns it can land in.
     */
    public GitRepository create(
            Principal caller,
            TenantId tenant,
            String kind,
            String url,
            String username,
            String password,
            String privateKey,
            String svnUrl,
            String svnUsername,
            String svnTrustAnchor,
            Instant now) {
        return create(
                caller,
                tenant,
                kind,
                url,
                username,
                password,
                privateKey,
                svnUrl,
                svnUsername,
                svnTrustAnchor,
                null,
                now);
    }

    /** The depth-carrying shape: the SVN row also carries its checkout depth (null means infinity). */
    public GitRepository create(
            Principal caller,
            TenantId tenant,
            String kind,
            String url,
            String username,
            String password,
            String privateKey,
            String svnUrl,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RepositoryKind parsedKind = RepositoryKind.parse(kind);
        String normalized;
        GitCredentials credentials;
        GitRepository repository;
        if (parsedKind == RepositoryKind.GIT) {
            if (present(svnUrl) || present(svnUsername) || present(svnTrustAnchor) || present(svnDepth)) {
                throw new IllegalArgumentException("a git repository does not carry svn fields");
            }
            normalized = GitUrls.require(url);
            credentials = new GitCredentials(username, password, privateKey);
            repository = new GitRepository(
                    UUID.randomUUID(),
                    tenant,
                    normalized,
                    credentials.username().trim(),
                    cipher.seal(credentials),
                    caller.id(),
                    now);
        } else {
            if (present(url) || present(username)) {
                throw new IllegalArgumentException("an svn repository does not carry git fields");
            }
            normalized = SvnUrls.require(svnUrl);
            credentials = new GitCredentials(svnUsername, password, privateKey);
            repository = GitRepository.svn(
                    UUID.randomUUID(),
                    tenant,
                    normalized,
                    credentials.username().trim(),
                    cipher.seal(credentials),
                    blankToNull(svnTrustAnchor),
                    blankToNull(svnDepth),
                    caller.id(),
                    now);
        }

        String detail = AuditDetails.of(
                "kind", parsedKind.name(), "url", repository.displayUrl(), "username", repository.displayUsername());
        unitOfWork.run(() -> {
            repositories.create(repository);
            audit.append(AuditEvent.of(
                    tenant, caller.id(), VERB, AuditTargets.REPOSITORY + repository.displayUrl(), detail, now));
            return null;
        });
        return repository;
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private static String blankToNull(String value) {
        return present(value) ? value.trim() : null;
    }
}
