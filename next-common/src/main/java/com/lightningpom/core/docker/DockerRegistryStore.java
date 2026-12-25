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
package com.lightningpom.core.docker;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The tenant-scoped registry rows. There is no update: a changed credential is a delete and a create. */
public interface DockerRegistryStore {

    List<DockerRegistry> list(TenantId tenant);

    /**
     * One page of registries for a caller's row scope. SELF means the rows the caller created
     * ({@code created_by}); CUSTOM ids are registry ids. The default slices {@link #list}.
     */
    default PageResult<DockerRegistry> page(
            TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        List<DockerRegistry> visible = list(tenant).stream()
                .filter(registry -> scope.allows(registry.id(), registry.createdBy(), callerId))
                .toList();
        int from = (int) Math.min(request.offset(), visible.size());
        int to = Math.min(from + request.size(), visible.size());
        return PageResult.of(visible.subList(from, to), visible.size(), request);
    }

    Optional<DockerRegistry> find(TenantId tenant, UUID id);

    /** The row a pull names by host, or empty when the tenant has not recorded one. */
    Optional<DockerRegistry> findByHost(TenantId tenant, String host);

    void create(DockerRegistry registry);

    boolean delete(TenantId tenant, UUID id);
}
