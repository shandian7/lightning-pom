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
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;

/**
 * Lists the tenant's git repositories. A read: the rows come back with their sealed column untouched, and
 * the answer is what the console's build screen shows as the pick-list a build configuration names.
 */
public final class ListGitRepositoriesUseCase {

    public static final Action ACTION = Action.READ_BUILDS;

    private final GitRepositoryStore repositories;

    public ListGitRepositoriesUseCase(GitRepositoryStore repositories) {
        this.repositories = repositories;
    }

    public List<GitRepository> list(Principal caller, TenantId tenant) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.GIT_REPOSITORY, tenant);
        return repositories.list(tenant).stream()
                .filter(repository -> scope.allows(repository.id(), repository.createdBy(), caller.id()))
                .toList();
    }

    /** One page, with SELF resolved to the repositories the caller added. */
    public PageResult<GitRepository> page(Principal caller, TenantId tenant, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.GIT_REPOSITORY, tenant);
        return repositories.page(tenant, scope, caller.id(), request);
    }
}
