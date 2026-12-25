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
package com.lightningpom.core.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped MCP clients. Revocation is a timestamp, never a delete, so the audit trail keeps its subject. */
public interface McpClientStore {

    PageResult<McpClient> page(TenantId tenant, PageRequest request);

    Optional<McpClient> find(TenantId tenant, UUID id);

    Optional<McpClient> findByClientId(TenantId tenant, String clientId);

    void create(McpClient client);

    boolean revoke(TenantId tenant, UUID id, Instant revokedAt);

    /** Records activity at most once a minute; a no-op update is cheaper than a write per tool call. */
    void touch(TenantId tenant, String clientId, Instant now);
}
