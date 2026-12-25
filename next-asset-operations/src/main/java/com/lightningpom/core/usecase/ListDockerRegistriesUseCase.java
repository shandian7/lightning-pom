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
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;

/**
 * Lists the registries a tenant may pull from. Operators may read the list because they may pull; the
 * sealed secret stays in the row and the answer never carries even the ciphertext.
 */
public final class ListDockerRegistriesUseCase {

    public static final Action ACTION = Action.READ_DOCKER;

    private final DockerRegistryStore registries;

    public ListDockerRegistriesUseCase(DockerRegistryStore registries) {
        this.registries = registries;
    }

    public List<DockerRegistry> list(Principal caller, TenantId tenant) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.DOCKER_REGISTRY, tenant);
        return registries.list(tenant).stream()
                .filter(registry -> scope.allows(registry.id(), registry.createdBy(), caller.id()))
                .toList();
    }

    /** One page, with SELF resolved to the registries the caller created. */
    public PageResult<DockerRegistry> page(Principal caller, TenantId tenant, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.DOCKER_REGISTRY, tenant);
        return registries.page(tenant, scope, caller.id(), request);
    }
}
