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
package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.CreateGitRepositoryUseCase;
import com.lightningpom.core.usecase.ListGitRepositoriesUseCase;
import com.lightningpom.pipeline.core.usecase.DeleteGitRepositoryUseCase;
import java.time.Instant;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The build's git repositories, as the identity service owns the delete of them.
 *
 * <p>Only the delete crosses the boundary: the create and the list live in the shared kernel, and the
 * service that owns the rows is the one that answers.
 */
@RestController
@RequestMapping("/internal/git-repository-client")
public class GitRepositoryClientController {

    private final DeleteGitRepositoryUseCase deleteRepository;
    private final CreateGitRepositoryUseCase createRepository;
    private final ListGitRepositoriesUseCase listRepositories;

    public GitRepositoryClientController(
            DeleteGitRepositoryUseCase deleteRepository,
            CreateGitRepositoryUseCase createRepository,
            ListGitRepositoriesUseCase listRepositories) {
        this.deleteRepository = deleteRepository;
        this.createRepository = createRepository;
        this.listRepositories = listRepositories;
    }

    /** One page of repositories, as the tenant sees them. */
    @PostMapping("/list-git-repositories")
    public PageResult<GitRepository> listGitRepositories(@RequestBody ListRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        PageRequest page = PageRequest.of(request.current(), request.size());
        return InternalCaller.call(() -> listRepositories.page(caller, tenant, page));
    }

    /** Creates one repository and seals its credential in the owning service. */
    @PostMapping("/create-git-repository")
    public GitRepository createGitRepository(@RequestBody CreateRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        Instant now = InternalCaller.instant(request.now());
        return InternalCaller.call(() -> createRepository.create(
                caller,
                tenant,
                request.kind(),
                request.url(),
                request.username(),
                request.password(),
                request.privateKey(),
                request.svnUrl(),
                request.svnUsername(),
                request.svnTrustAnchor(),
                request.svnDepth(),
                now));
    }

    /** Removes one repository; the answer says whether there was one to remove. */
    @PostMapping("/delete-git-repository")
    public void deleteGitRepository(@RequestBody DeleteRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        UUID repositoryId = InternalCaller.id(request.repositoryId(), "repositoryId");
        InternalCaller.call(() -> {
            deleteRepository.delete(caller, tenant, repositoryId, InternalCaller.instant(request.now()));
            return null;
        });
    }

    /** The delete's request: who asks, which tenant, which repository and when. */
    public record DeleteRequest(String callerId, String tenantId, String repositoryId, String now) {}

    /** The list's request: who asks, which tenant, and the page. */
    public record ListRequest(String callerId, String tenantId, Integer current, Integer size) {}

    /** The create's request: the git/svn shape and the credential that is never read back. */
    public record CreateRequest(
            String callerId,
            String tenantId,
            String kind,
            String url,
            String username,
            String password,
            String privateKey,
            String svnUrl,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth,
            String now) {}
}
