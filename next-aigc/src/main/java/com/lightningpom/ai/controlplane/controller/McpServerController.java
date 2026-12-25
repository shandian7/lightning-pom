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
package com.lightningpom.ai.controlplane.controller;

import com.lightningpom.ai.controlplane.mcp.McpServerService;
import com.lightningpom.ai.core.mcp.McpServerStore;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/mcp-servers")
public class McpServerController {

    private final McpServerService servers;
    private final McpServerStore store;
    private final com.lightningpom.ai.controlplane.mcp.McpToolCatalogService catalog;

    public McpServerController(
            McpServerService servers,
            McpServerStore store,
            com.lightningpom.ai.controlplane.mcp.McpToolCatalogService catalog) {
        this.servers = servers;
        this.store = store;
        this.catalog = catalog;
    }

    @GetMapping
    public PageResult<McpServerView> page(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(required = false) Integer current,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Boolean enabled) {
        PageResult<McpServer> page = servers.page(caller, current, size, q, enabled);
        return page.map(server -> view(caller, server));
    }

    @GetMapping("/selectable")
    public List<SelectableServerView> selectable(@AuthenticationPrincipal Principal caller) {
        servers.requireUse(caller);
        return store.listSelectable(caller.tenant()).stream()
                .map(server -> {
                    int count =
                            store.listTools(caller.tenant(), server.id(), true).size();
                    return new SelectableServerView(server.id(), server.name(), server.description(), count);
                })
                .toList();
    }

    @GetMapping("/{id}")
    public McpServerView get(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return view(caller, servers.get(caller, id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public McpServerView create(@AuthenticationPrincipal Principal caller, @RequestBody McpServerBody body) {
        return view(caller, servers.create(caller, body.toDraft()));
    }

    @PutMapping("/{id}")
    public McpServerView update(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @RequestBody McpServerBody body) {
        return view(caller, servers.update(caller, id, body.toDraft()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        servers.delete(caller, id);
    }

    @GetMapping("/{id}/tools")
    public PageResult<McpToolView> tools(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID id,
            @RequestParam(required = false) Integer current,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) McpServerTool.ReviewStatus reviewStatus,
            @RequestParam(required = false) Boolean present) {
        PageResult<McpServerTool> page = servers.tools(caller, id, current, size, reviewStatus, present);
        return page.map(McpToolView::of);
    }

    @PostMapping("/{id}/test")
    public McpToolCatalogServiceView test(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return McpToolCatalogServiceView.of(catalog.test(caller, id));
    }

    @PostMapping("/{id}/tools/sync")
    public McpServerStore.SyncCounts sync(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return catalog.sync(caller, id);
    }

    @PostMapping("/{id}/tools/{toolId}/review")
    public McpToolView review(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID id,
            @PathVariable UUID toolId,
            @RequestBody McpToolReviewBody body) {
        return McpToolView.of(servers.review(
                caller, id, toolId, new McpServerService.ReviewDraft(body.decision(), body.riskClass())));
    }

    private McpServerView view(Principal caller, McpServer server) {
        List<String> names = server.headersSecret() == null ? List.of() : servers.openHeaderNames(caller, server);
        List<McpServerTool> tools = store.listTools(caller.tenant(), server.id(), false);
        int approved =
                (int) tools.stream().filter(McpServerTool::approvedAndCurrent).count();
        int pending = (int) tools.stream()
                .filter(tool -> tool.reviewStatus() == McpServerTool.ReviewStatus.PENDING)
                .count();
        int missing = (int) tools.stream().filter(tool -> !tool.present()).count();
        return new McpServerView(
                server.id(),
                server.name(),
                server.description(),
                server.transport(),
                server.url(),
                server.enabled(),
                server.requestTimeoutMillis(),
                server.headersSecret() != null,
                names,
                server.createdBy(),
                server.createdAt().toEpochMilli(),
                server.updatedBy(),
                server.updatedAt().toEpochMilli(),
                tools.size(),
                approved,
                pending,
                missing);
    }

    public record McpServerBody(
            String name,
            String description,
            String url,
            Map<String, String> headers,
            Boolean enabled,
            Integer requestTimeoutMillis) {
        McpServerService.ServerDraft toDraft() {
            return new McpServerService.ServerDraft(name, description, url, headers, enabled, requestTimeoutMillis);
        }
    }

    public record SelectableServerView(UUID id, String name, String description, int approvedToolCount) {}

    public record McpToolReviewBody(String decision, McpServerTool.RiskClass riskClass) {}

    public record McpToolCatalogServiceView(
            boolean ok,
            String category,
            String protocolVersion,
            String serverName,
            String serverVersion,
            Integer toolCount,
            String message) {
        static McpToolCatalogServiceView of(
                com.lightningpom.ai.controlplane.mcp.McpToolCatalogService.ConnectionTest test) {
            return new McpToolCatalogServiceView(
                    test.ok(),
                    test.category(),
                    test.protocolVersion(),
                    test.serverName(),
                    test.serverVersion(),
                    test.toolCount(),
                    test.message());
        }
    }
}
