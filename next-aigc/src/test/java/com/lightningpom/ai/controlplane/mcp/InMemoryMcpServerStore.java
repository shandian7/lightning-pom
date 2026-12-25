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
package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.ai.core.mcp.McpServerStore;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** A store that keeps what it is told, so a test measures the service's own rules and not a database. */
public final class InMemoryMcpServerStore implements McpServerStore {

    private final Map<String, McpServer> servers = new LinkedHashMap<>();
    private final Map<String, McpServerTool> tools = new LinkedHashMap<>();

    @Override
    public PageResult<McpServer> pageServers(TenantId tenant, PageRequest request, String query, Boolean enabled) {
        List<McpServer> rows = servers.values().stream()
                .filter(server -> server.tenant().equals(tenant))
                .filter(server -> query == null || server.name().toLowerCase().contains(query.toLowerCase()))
                .filter(server -> enabled == null || server.enabled() == enabled)
                .toList();
        return PageResult.of(rows, rows.size(), request);
    }

    @Override
    public Optional<McpServer> findServer(TenantId tenant, UUID id) {
        return Optional.ofNullable(servers.get(key(tenant, id)));
    }

    @Override
    public void createServer(McpServer server) {
        servers.put(key(server.tenant(), server.id()), server);
    }

    @Override
    public boolean updateServer(McpServer server) {
        return servers.put(key(server.tenant(), server.id()), server) != null;
    }

    @Override
    public boolean deleteServer(TenantId tenant, UUID id) {
        return servers.remove(key(tenant, id)) != null;
    }

    @Override
    public PageResult<McpServerTool> pageTools(
            TenantId tenant,
            UUID serverId,
            PageRequest request,
            McpServerTool.ReviewStatus reviewStatus,
            Boolean present) {
        List<McpServerTool> rows = tools.values().stream()
                .filter(tool -> tool.tenant().equals(tenant) && tool.serverId().equals(serverId))
                .filter(tool -> reviewStatus == null || tool.reviewStatus() == reviewStatus)
                .filter(tool -> present == null || tool.present() == present)
                .toList();
        return PageResult.of(rows, rows.size(), request);
    }

    @Override
    public Optional<McpServerTool> findTool(TenantId tenant, UUID serverId, UUID toolId) {
        return Optional.ofNullable(tools.get(toolKey(tenant, serverId, toolId)));
    }

    @Override
    public List<McpServerTool> listTools(TenantId tenant, UUID serverId, boolean approvedOnly) {
        return tools.values().stream()
                .filter(tool -> tool.tenant().equals(tenant) && tool.serverId().equals(serverId))
                .filter(tool -> !approvedOnly || tool.approvedAndCurrent())
                .toList();
    }

    @Override
    public SyncCounts replaceDiscoveredTools(
            TenantId tenant, UUID serverId, List<DiscoveredTool> discovered, Instant now) {
        List<McpServerTool> existing = listTools(tenant, serverId, false);
        Map<String, McpServerTool> byName = new LinkedHashMap<>();
        existing.forEach(tool -> byName.put(tool.name(), tool));
        java.util.Set<String> seen = new java.util.HashSet<>();
        int added = 0;
        int changed = 0;
        for (DiscoveredTool tool : discovered) {
            if (!seen.add(tool.name())) {
                throw new IllegalArgumentException("duplicate remote tool name " + tool.name());
            }
            McpServerTool old = byName.get(tool.name());
            if (old == null) {
                putTool(new McpServerTool(
                        tenant,
                        serverId,
                        UUID.randomUUID(),
                        tool.name(),
                        tool.description(),
                        tool.inputSchemaJson(),
                        tool.definitionJson(),
                        tool.definitionSha256(),
                        tool.annotationsJson(),
                        true,
                        McpServerTool.ReviewStatus.PENDING,
                        null,
                        null,
                        null,
                        null,
                        now,
                        now,
                        now));
                added++;
            } else if (!old.definitionSha256().equals(tool.definitionSha256())) {
                putTool(new McpServerTool(
                        tenant,
                        serverId,
                        old.id(),
                        tool.name(),
                        tool.description(),
                        tool.inputSchemaJson(),
                        tool.definitionJson(),
                        tool.definitionSha256(),
                        tool.annotationsJson(),
                        true,
                        McpServerTool.ReviewStatus.PENDING,
                        null,
                        null,
                        null,
                        null,
                        now,
                        old.createdAt(),
                        now));
                changed++;
            } else {
                putTool(new McpServerTool(
                        tenant,
                        serverId,
                        old.id(),
                        old.name(),
                        old.description(),
                        old.inputSchemaJson(),
                        old.definitionJson(),
                        old.definitionSha256(),
                        old.annotationsJson(),
                        true,
                        old.reviewStatus(),
                        old.riskClass(),
                        old.approvedDefinitionSha256(),
                        old.approvedBy(),
                        old.approvedAt(),
                        now,
                        old.createdAt(),
                        now));
            }
        }
        int missing = 0;
        for (McpServerTool old : existing) {
            if (!seen.contains(old.name()) && old.present()) {
                putTool(new McpServerTool(
                        tenant,
                        serverId,
                        old.id(),
                        old.name(),
                        old.description(),
                        old.inputSchemaJson(),
                        old.definitionJson(),
                        old.definitionSha256(),
                        old.annotationsJson(),
                        false,
                        old.reviewStatus(),
                        old.riskClass(),
                        old.approvedDefinitionSha256(),
                        old.approvedBy(),
                        old.approvedAt(),
                        old.lastSeenAt(),
                        old.createdAt(),
                        now));
                missing++;
            }
        }
        return new SyncCounts(added, changed, missing, discovered.size());
    }

    @Override
    public boolean reviewTool(
            TenantId tenant,
            UUID serverId,
            UUID toolId,
            McpServerTool.ReviewStatus status,
            McpServerTool.RiskClass riskClass,
            String approvedDefinitionSha256,
            String approvedBy,
            Instant approvedAt,
            Instant now) {
        McpServerTool old = tools.get(toolKey(tenant, serverId, toolId));
        if (old == null) {
            return false;
        }
        tools.put(
                toolKey(tenant, serverId, toolId),
                new McpServerTool(
                        old.tenant(),
                        old.serverId(),
                        old.id(),
                        old.name(),
                        old.description(),
                        old.inputSchemaJson(),
                        old.definitionJson(),
                        old.definitionSha256(),
                        old.annotationsJson(),
                        old.present(),
                        status,
                        riskClass,
                        approvedDefinitionSha256,
                        approvedBy,
                        approvedAt,
                        old.lastSeenAt(),
                        old.createdAt(),
                        now));
        return true;
    }

    @Override
    public List<McpServer> listSelectable(TenantId tenant) {
        return servers.values().stream()
                .filter(server -> server.tenant().equals(tenant) && server.enabled())
                .filter(server -> !listTools(tenant, server.id(), true).isEmpty())
                .toList();
    }

    void putTool(McpServerTool tool) {
        tools.put(toolKey(tool.tenant(), tool.serverId(), tool.id()), tool);
    }

    private static String key(TenantId tenant, UUID id) {
        return tenant.value() + "/" + id;
    }

    private static String toolKey(TenantId tenant, UUID serverId, UUID toolId) {
        return tenant.value() + "/" + serverId + "/" + toolId;
    }
}
