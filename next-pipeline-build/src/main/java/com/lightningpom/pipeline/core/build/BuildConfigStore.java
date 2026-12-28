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
package com.lightningpom.pipeline.core.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * The tenant-scoped store for build configurations. The optimistic update mirrors the script store's: two
 * operators editing one configuration must not silently overwrite each other.
 */
public interface BuildConfigStore {

    List<BuildConfig> list(TenantId tenant);

    /**
     * One page of configurations for a caller's row scope. SELF means the configurations the
     * caller created ({@code created_by}); CUSTOM ids are configuration ids. The default slices
     * {@link #list} for adapters without a database.
     */
    default PageResult<BuildConfig> page(
            TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
        String needle = query == null ? null : query.toLowerCase(Locale.ROOT);
        List<BuildConfig> visible = list(tenant).stream()
                .filter(config -> scope.allows(config.id(), config.createdBy(), callerId))
                .filter(config ->
                        needle == null || config.name().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
        int from = (int) Math.min(request.offset(), visible.size());
        int to = Math.min(from + request.size(), visible.size());
        return PageResult.of(visible.subList(from, to), visible.size(), request);
    }

    Optional<BuildConfig> find(TenantId tenant, UUID id);

    /**
     * The row by its own id, without a tenant: the webhook door cannot know the tenant before it has read the
     * configuration, and the id is a UUID minted here rather than a name a caller can guess across rows.
     */
    Optional<BuildConfig> findById(UUID id);

    Optional<BuildConfig> findByName(TenantId tenant, String name);

    /** The configurations that point at one repository - the read a repository delete consults. */
    List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId);

    /** @throws BuildConfigNameTakenException when the tenant already has a configuration with that name */
    void create(BuildConfig config);

    /**
     * Replaces the row only when it still carries the caller's snapshot.
     *
     * @return false when another write landed between the read and this update
     */
    boolean update(BuildConfig config, Instant expectedUpdatedAt);

    boolean delete(TenantId tenant, UUID id);
}
