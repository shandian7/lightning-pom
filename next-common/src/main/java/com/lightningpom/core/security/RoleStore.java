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

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.UUID;

/** Reads tenant roles; writes arrive with the role-management slice. */
public interface RoleStore {

    List<RoleDefinition> list(TenantId tenant);

    /** The role ids currently assigned to one member; empty when the member has no dynamic roles. */
    default List<UUID> memberRoleIds(TenantId tenant, UUID userId) {
        return List.of();
    }
}
