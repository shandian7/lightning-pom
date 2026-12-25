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
package com.lightningpom.ai.core.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped persistence for external MCP servers and their reviewed tool catalogues. */
public interface McpServerStore {

    PageResult<McpServer> pageServers(TenantId tenant, PageRequest request, String query, Boolean enabled);

    Optional<McpServer> findServer(TenantId tenant, UUID id);

    void createServer(McpServer server);

    boolean updateServer(McpServer server);

    boolean deleteServer(TenantId tenant, UUID id);

    PageResult<McpServerTool> pageTools(
            TenantId tenant,
            UUID serverId,
            PageRequest request,
            McpServerTool.ReviewStatus reviewStatus,
            Boolean present);

    Optional<McpServerTool> findTool(TenantId tenant, UUID serverId, UUID toolId);

    List<McpServerTool> listTools(TenantId tenant, UUID serverId, boolean approvedOnly);

    /**
     * Replaces the successful discovery snapshot. Existing UUIDs and review state are retained only when
     * the complete definition hash is unchanged; missing names become present=false.
     */
    SyncCounts replaceDiscoveredTools(TenantId tenant, UUID serverId, List<DiscoveredTool> tools, Instant now);

    boolean reviewTool(
            TenantId tenant,
            UUID serverId,
            UUID toolId,
            McpServerTool.ReviewStatus status,
            McpServerTool.RiskClass riskClass,
            String approvedDefinitionSha256,
            String approvedBy,
            Instant approvedAt,
            Instant now);

    List<McpServer> listSelectable(TenantId tenant);

    record DiscoveredTool(
            String name,
            String description,
            String inputSchemaJson,
            String definitionJson,
            String definitionSha256,
            String annotationsJson) {}

    record SyncCounts(int added, int changed, int missing, int total) {}
}
