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
package com.lightningpom.asset.core.script;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The tenant-scoped store for scripts. Every method takes the tenant as a required argument; there is
 * deliberately no "list everything" method, because the one caller that forgot a tenant would be the one
 * that read another tenant's script bodies.
 */
public interface ScriptStore {

    /**
     * One page of the script library for a caller's row scope. SELF means "scripts I created",
     * so the owner column is {@code created_by}; CUSTOM ids are script ids. The JDBC adapter pages in
     * SQL; an adapter without a database uses {@link com.lightningpom.core.page.PageSlices#of}.
     */
    /** @param query a name fragment to match, or null for the unfiltered page */
    PageResult<Script> page(TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request);

    Optional<Script> find(TenantId tenant, UUID id);

    Optional<Script> findByName(TenantId tenant, String name);

    /** @throws ScriptNameTakenException when the tenant already has a script with that name */
    void create(Script script);

    /**
     * Replaces the row only when it still carries the caller's snapshot, the same optimistic shape the asset
     * registry uses: two operators editing one script must not silently overwrite each other.
     *
     * @return false when another write landed between the read and this update
     */
    boolean update(Script script, Instant expectedUpdatedAt);

    boolean delete(TenantId tenant, UUID id);
}
