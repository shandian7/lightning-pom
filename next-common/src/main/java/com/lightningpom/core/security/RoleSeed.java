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
package com.lightningpom.core.security;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** One built-in role as RoleBootstrap writes it into a tenant. */
public record RoleSeed(
        UUID templateId,
        String slug,
        String nameKey,
        Set<Action> actions,
        Set<String> menus,
        Set<ResourceType> tenantScopedResources) {

    public RoleSeed {
        Objects.requireNonNull(templateId, "templateId");
        Objects.requireNonNull(slug, "slug");
        Objects.requireNonNull(nameKey, "nameKey");
        actions = Set.copyOf(actions);
        menus = Set.copyOf(menus);
        tenantScopedResources = Set.copyOf(tenantScopedResources);
    }
}
