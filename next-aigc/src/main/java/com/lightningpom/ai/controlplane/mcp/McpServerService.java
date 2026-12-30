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

import com.lightningpom.ai.controlplane.mcp.client.McpHeaderPolicy;
import com.lightningpom.ai.controlplane.mcp.client.McpNetworkGuard;
import com.lightningpom.ai.core.mcp.McpServerStore;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Configuration, secret handling, review and audit for outbound MCP servers. */
public final class McpServerService {

    public static final String CREATE_ACTION = "mcp.server.create";
    public static final String UPDATE_ACTION = "mcp.server.update";
    public static final String DELETE_ACTION = "mcp.server.delete";
    public static final String TOOL_REVIEW_ACTION = "mcp.server_tool.review";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final McpServerStore store;
    private final McpServerSecretCipher cipher;
    private final McpNetworkGuard network;
    private final McpToolSchemaPolicy schemaPolicy;
    private final AuditRecorder audit;
    private final Clock clock;

    public McpServerService(
            McpServerStore store,
            McpServerSecretCipher cipher,
            McpNetworkGuard network,
            McpToolSchemaPolicy schemaPolicy,
            AuditRecorder audit,
            Clock clock) {
        this.store = store;
        this.cipher = cipher;
        this.network = network;
        this.schemaPolicy = schemaPolicy;
        this.audit = audit;
        this.clock = clock;
    }

    public PageResult<McpServer> page(Principal caller, Integer current, Integer size, String query, Boolean enabled) {
        requireManage(caller);
        return store.pageServers(caller.tenant(), PageRequest.of(current, size), query, enabled);
    }

    public McpServer get(Principal caller, UUID id) {
        requireManage(caller);
        return find(caller, id);
    }

    public McpServer create(Principal caller, ServerDraft draft) {
        requireManage(caller);
        Instant now = clock.instant();
        UUID id = UUID.randomUUID();
        ValidatedDraft valid = validate(draft);
        McpServer server = new McpServer(
                caller.tenant(),
                id,
                valid.name(),
                valid.description(),
                McpServer.STREAMABLE,
                valid.url(),
                valid.headersJson() == null ? null : cipher.seal(caller.tenant(), id.toString(), valid.headersJson()),
                null,
                valid.enabled(),
                valid.timeout(),
                caller.id(),
                now,
                caller.id(),
                now);
        store.createServer(server);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                CREATE_ACTION,
                AuditTargets.MCP_SERVER + id,
                AuditDetails.of("serverId", id, "name", server.name(), "transport", server.transport()),
                clock.instant()));
        return server;
    }

    public McpServer update(Principal caller, UUID id, ServerDraft draft) {
        requireManage(caller);
        McpServer old = find(caller, id);
        ValidatedDraft valid = validate(draft);
        McpServer updated = new McpServer(
                old.tenant(),
                old.id(),
                valid.name(),
                valid.description(),
                old.transport(),
                valid.url(),
                valid.headersJson() == null
                        ? valid.replaceHeaders() ? null : old.headersSecret()
                        : cipher.seal(caller.tenant(), id.toString(), valid.headersJson()),
                null,
                valid.enabled(),
                valid.timeout(),
                old.createdBy(),
                old.createdAt(),
                caller.id(),
                clock.instant());
        if (!valid.replaceHeaders() && draft.headers() == null) {
            updated = new McpServer(
                    old.tenant(),
                    old.id(),
                    valid.name(),
                    valid.description(),
                    old.transport(),
                    valid.url(),
                    old.headersSecret(),
                    old.headersKeyVersion(),
                    valid.enabled(),
                    valid.timeout(),
                    old.createdBy(),
                    old.createdAt(),
                    caller.id(),
                    clock.instant());
        }
        store.updateServer(updated);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                UPDATE_ACTION,
                AuditTargets.MCP_SERVER + id,
                AuditDetails.of(
                        "serverId",
                        id,
                        "name",
                        updated.name(),
                        "urlChanged",
                        !old.url().equals(updated.url()),
                        "headersChanged",
                        valid.replaceHeaders(),
                        "enabledChanged",
                        old.enabled() != updated.enabled(),
                        "timeoutChanged",
                        old.requestTimeoutMillis() != updated.requestTimeoutMillis()),
                clock.instant()));
        return updated;
    }

    public void delete(Principal caller, UUID id) {
        requireManage(caller);
        McpServer server = find(caller, id);
        store.deleteServer(caller.tenant(), id);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                DELETE_ACTION,
                AuditTargets.MCP_SERVER + id,
                AuditDetails.of("serverId", id, "name", server.name()),
                clock.instant()));
    }

    public PageResult<McpServerTool> tools(
            Principal caller,
            UUID serverId,
            Integer current,
            Integer size,
            McpServerTool.ReviewStatus status,
            Boolean present) {
        requireManage(caller);
        find(caller, serverId);
        return store.pageTools(caller.tenant(), serverId, PageRequest.of(current, size), status, present);
    }

    public McpServerTool review(Principal caller, UUID serverId, UUID toolId, ReviewDraft draft) {
        requireManage(caller);
        find(caller, serverId);
        McpServerTool tool = store.findTool(caller.tenant(), serverId, toolId)
                .orElseThrow(() -> new McpServerNotFoundException("no such MCP tool"));
        McpServerTool.ReviewStatus status;
        McpServerTool.RiskClass risk;
        String approvedHash = null;
        Instant approvedAt = null;
        if ("APPROVED".equals(draft.decision())) {
            if (draft.riskClass() == McpServerTool.RiskClass.WRITE) {
                throw new IllegalArgumentException("WRITE_REVIEW_NOT_AVAILABLE");
            }
            if (draft.riskClass() != McpServerTool.RiskClass.READ_ONLY) {
                throw new IllegalArgumentException("READ_ONLY risk classification is required");
            }
            try {
                schemaPolicy.requireSupported(McpJson.read(tool.inputSchemaJson(), Map.class));
            } catch (IllegalArgumentException failure) {
                // The policy's findings name remote-controlled paths; keep them out of the API answer.
                throw new McpToolSchemaUnsupportedException();
            }
            status = McpServerTool.ReviewStatus.APPROVED;
            risk = McpServerTool.RiskClass.READ_ONLY;
            approvedHash = tool.definitionSha256();
            approvedAt = clock.instant();
        } else if ("BLOCKED".equals(draft.decision())) {
            status = McpServerTool.ReviewStatus.BLOCKED;
            risk = null;
        } else {
            throw new IllegalArgumentException("decision must be APPROVED or BLOCKED");
        }
        store.reviewTool(
                caller.tenant(),
                serverId,
                toolId,
                status,
                risk,
                approvedHash,
                status == McpServerTool.ReviewStatus.APPROVED ? caller.id() : null,
                approvedAt,
                clock.instant());
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                TOOL_REVIEW_ACTION,
                AuditTargets.MCP_SERVER + serverId,
                AuditDetails.of(
                        "serverId",
                        serverId,
                        "toolId",
                        toolId,
                        "tool",
                        tool.name(),
                        "decision",
                        status.name(),
                        "riskClass",
                        risk == null ? "NONE" : risk.name(),
                        "definitionSha256",
                        tool.definitionSha256()),
                clock.instant()));
        return store.findTool(caller.tenant(), serverId, toolId).orElseThrow();
    }

    public String openHeaders(Principal caller, McpServer server) {
        if (server.headersSecret() == null) {
            return "{}";
        }
        return cipher.open(caller.tenant(), server.id().toString(), server.headersSecret());
    }

    public List<String> openHeaderNames(Principal caller, McpServer server) {
        return McpHeaderPolicy.validate(JSON.readValue(openHeaders(caller, server), Map.class)).keySet().stream()
                .sorted()
                .toList();
    }

    public McpServer find(Principal caller, UUID id) {
        return store.findServer(caller.tenant(), id)
                .orElseThrow(() -> new McpServerNotFoundException("no such MCP server"));
    }

    public void requireManage(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_MCP_SERVERS, caller.tenant());
    }

    public void requireUse(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.USE_EXTERNAL_MCP, caller.tenant());
    }

    private ValidatedDraft validate(ServerDraft draft) {
        if (draft == null) {
            throw new IllegalArgumentException("a server body is required");
        }
        String name = name(draft);
        String description = description(draft);
        String url = network.validateUrl(draft.url()).toString();
        int timeout = timeout(draft);
        HeaderPatch headers = headers(draft);
        return new ValidatedDraft(
                name,
                description,
                url,
                headers.json(),
                headers.replace(),
                draft.enabled() == null || draft.enabled(),
                timeout);
    }

    private static String name(ServerDraft draft) {
        String name = draft.name() == null ? "" : draft.name().strip();
        if (name.isEmpty() || name.length() > 128) {
            throw new IllegalArgumentException("name is required and at most 128 characters");
        }
        return name;
    }

    private static String description(ServerDraft draft) {
        String description =
                draft.description() == null ? null : draft.description().strip();
        if (description != null && description.length() > 500) {
            throw new IllegalArgumentException("description is at most 500 characters");
        }
        return description;
    }

    private static int timeout(ServerDraft draft) {
        int timeout = draft.requestTimeoutMillis() == null ? 30_000 : draft.requestTimeoutMillis();
        if (timeout < 5_000 || timeout > 120_000) {
            throw new IllegalArgumentException("requestTimeoutMillis must be between 5000 and 120000");
        }
        return timeout;
    }

    private static HeaderPatch headers(ServerDraft draft) {
        if (draft.headers() == null) {
            return new HeaderPatch(null, false);
        }
        Map<String, String> headers = McpHeaderPolicy.validate(draft.headers());
        // An empty object clears the headers: there is nothing to seal, and a sealed empty envelope
        // would still read as "this server has headers" in the management view.
        return new HeaderPatch(headers.isEmpty() ? null : JSON.writeValueAsString(headers), true);
    }

    public record ServerDraft(
            String name,
            String description,
            String url,
            Map<String, String> headers,
            Boolean enabled,
            Integer requestTimeoutMillis) {}

    public record ReviewDraft(String decision, McpServerTool.RiskClass riskClass) {}

    private record ValidatedDraft(
            String name,
            String description,
            String url,
            String headersJson,
            boolean replaceHeaders,
            boolean enabled,
            int timeout) {}

    private record HeaderPatch(String json, boolean replace) {}
}
