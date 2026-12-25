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
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The tenant-scoped repository rows. There is no update: a changed credential is a delete and a create. */
public interface GitRepositoryStore {

    List<GitRepository> list(TenantId tenant);

    /**
     * One page of repositories for a caller's row scope. SELF means the rows the caller created
     * ({@code created_by}); CUSTOM ids are repository ids. The default slices {@link #list}.
     */
    default PageResult<GitRepository> page(TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        List<GitRepository> visible = list(tenant).stream()
                .filter(repository -> scope.allows(repository.id(), repository.createdBy(), callerId))
                .toList();
        int from = (int) Math.min(request.offset(), visible.size());
        int to = Math.min(from + request.size(), visible.size());
        return PageResult.of(visible.subList(from, to), visible.size(), request);
    }

    Optional<GitRepository> find(TenantId tenant, UUID id);

    /** The row a build configuration names by url, or empty when the tenant has not recorded one. */
    Optional<GitRepository> findByUrl(TenantId tenant, String url);

    void create(GitRepository repository);

    boolean delete(TenantId tenant, UUID id);
}
