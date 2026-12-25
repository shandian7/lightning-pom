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

/** The configured scope of one role for one resource type, before the multi-role union. */
public record ScopeSpec(ScopeKind kind, Set<UUID> ids) {

    public ScopeSpec {
        Objects.requireNonNull(kind, "kind");
        ids = Set.copyOf(ids);
        if (kind == ScopeKind.CUSTOM && ids.isEmpty()) {
            throw new RoleValidationException("CUSTOM_SCOPE_EMPTY", "a CUSTOM scope needs at least one resource id");
        }
        if (kind != ScopeKind.CUSTOM && !ids.isEmpty()) {
            throw new RoleValidationException("CUSTOM_SCOPE_IDS", "only a CUSTOM scope carries ids");
        }
    }

    public static ScopeSpec tenantWide() {
        return new ScopeSpec(ScopeKind.TENANT, Set.of());
    }

    public static ScopeSpec selfOnly() {
        return new ScopeSpec(ScopeKind.SELF, Set.of());
    }
}
