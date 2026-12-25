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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.client.GitRepositoryClient;
import com.lightningpom.identity.core.identity.UserDirectory;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The git repositories a tenant may build from.
 *
 * <p>Three routes, not four: a changed credential is a delete and a create, so there is no update that could
 * leave a row half-old. The create answer carries the row without its secrets; the list carries no ciphertext
 * either, because a caller who may trigger a build does not need to read the envelope.
 *
 * <p>The delete crosses to the pipeline-build service, which owns the rows; the create and the list live in
 * the shared kernel and are called directly.
 */
@RestController
@RequestMapping("/api/v1/git-repositories")
public class GitRepositoryController {

    private final GitRepositoryClient repositories;
    private final Clock clock;
    private final UserDirectory users;

    public GitRepositoryController(GitRepositoryClient repositories, Clock clock, UserDirectory users) {
        this.repositories = repositories;
        this.clock = clock;
        this.users = users;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RepositoryView create(@AuthenticationPrincipal Principal caller, @RequestBody CreateRepository body) {
        GitRepository repository = repositories.createGitRepository(
                caller,
                caller.tenant(),
                body.kind(),
                body.url(),
                body.username(),
                body.password(),
                body.privateKey(),
                body.svnUrl(),
                body.svnUsername(),
                body.svnTrustAnchor(),
                body.svnDepth(),
                clock.instant());
        return view(repository, users.namesOf(List.of(repository.createdBy())));
    }

    @GetMapping
    public PageResult<RepositoryView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        PageResult<GitRepository> page =
                repositories.pageGitRepositories(caller, caller.tenant(), PageRequest.of(current, size));
        Map<String, String> names = users.namesOf(page.records().stream()
                .<String>mapMulti((repository, target) -> target.accept(repository.createdBy()))
                .toList());
        return page.map(repository -> view(repository, names));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        repositories.deleteGitRepository(caller, caller.tenant(), Uuids.repository(id), clock.instant());
    }

    private static RepositoryView view(GitRepository repository, Map<String, String> names) {
        return new RepositoryView(
                repository.id(),
                repository.kind().name(),
                repository.url(),
                repository.svnUrl(),
                repository.username(),
                repository.svnUsername(),
                repository.svnTrustAnchor(),
                repository.svnDepth(),
                repository.createdBy(),
                names.get(repository.createdBy()),
                repository.createdAt().toEpochMilli());
    }

    /**
     * The git fields and the svn fields are alternatives selected by {@code kind}; the secret is
     * {@code password} or {@code privateKey} for either protocol and is never read back. A body that names
     * one kind and fills the other kind's fields is refused by the use case rather than guessed at.
     */
    public record CreateRepository(
            String kind,
            String url,
            String username,
            String password,
            String privateKey,
            String svnUrl,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth) {}

    /** The readable name rides beside the id; it is absent when no account answers, and the console keeps the id. */
    public record RepositoryView(
            UUID id,
            String kind,
            String url,
            String svnUrl,
            String username,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth,
            String createdBy,
            String createdByName,
            long createdAtEpochMillis) {}
}
