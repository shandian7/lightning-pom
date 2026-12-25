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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.mcp.client.McpNetworkGuard;
import com.lightningpom.ai.controlplane.mcp.client.McpTransportException;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The outbound server configuration: what it accepts, what it refuses, how the headers are sealed, and
 * what the review of one tool may and may not say.
 */
class McpServerServiceTest {

    private static final Instant AT = Instant.parse("2026-12-10T08:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

    @Test
    void aCreatedServerKeepsItsHeadersSealedAndNamesThemOnly() {
        Recording recorder = new Recording();
        McpServerService service = service(recorder);

        McpServer server = service.create(
                OWNER,
                new McpServerService.ServerDraft(
                        "  Production ops  ",
                        " Read-only operational tools ",
                        "https://mcp.example.com/mcp",
                        Map.of("Authorization", "Bearer secret", "X-Workspace", "ops"),
                        true,
                        30_000));

        assertEquals("Production ops", server.name());
        assertEquals("Read-only operational tools", server.description());
        assertEquals("STREAMABLE", server.transport());
        assertEquals(TENANT, server.tenant());
        assertTrue(server.enabled());
        assertTrue(server.headersSecret().ciphertext().contains("Bearer secret"));
        assertEquals(List.of("Authorization", "X-Workspace"), service.openHeaderNames(OWNER, server));
        assertEquals("mcp.server.create", recorder.events.getFirst().action());
        assertEquals(1, recorder.events.size());
    }

    @Test
    void aServerWithoutHeadersStoresNoSecretAtAll() {
        McpServerService service = service(new Recording());

        McpServer server = service.create(
                OWNER,
                new McpServerService.ServerDraft("No headers", null, "https://mcp.example.com/mcp", null, true, null));

        assertNull(server.headersSecret());
        assertEquals("{}", service.openHeaders(OWNER, server));
        assertEquals(List.of(), service.openHeaderNames(OWNER, server));
    }

    @Test
    void aRefusedBodyNeverReachesTheStore() {
        Recording recorder = new Recording();
        McpServerService service = service(recorder);

        assertThrows(
                IllegalArgumentException.class,
                () -> service.create(
                        OWNER,
                        new McpServerService.ServerDraft("  ", null, "https://mcp.example.com/mcp", null, true, null)));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.create(
                        OWNER,
                        new McpServerService.ServerDraft(
                                "ok", "x".repeat(501), "https://mcp.example.com/mcp", null, true, null)));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.create(
                        OWNER,
                        new McpServerService.ServerDraft(
                                "ok", null, "https://mcp.example.com/mcp", null, true, 1_000)));
        assertThrows(
                McpTransportException.class,
                () -> service.create(
                        OWNER,
                        new McpServerService.ServerDraft(
                                "ok", null, "https://mcp.example.com/mcp", Map.of("Host", "elsewhere"), true, null)));
        assertThrows(
                McpTransportException.class,
                () -> service.create(
                        OWNER,
                        new McpServerService.ServerDraft(
                                "ok", null, "https://mcp.example.com/mcp", Map.of("Cookie", "a=b"), true, null)));
        assertThrows(
                McpTransportException.class,
                () -> service.create(
                        OWNER,
                        new McpServerService.ServerDraft(
                                "ok", null, "https://mcp.example.com/mcp", Map.of("Bad Name", "v"), true, null)));
        assertThrows(
                McpTransportException.class,
                () -> service.create(
                        OWNER,
                        new McpServerService.ServerDraft("ok", null, "http://mcp.example.com/mcp", null, true, null)));
        assertThrows(
                McpTransportException.class,
                () -> service.create(
                        OWNER, new McpServerService.ServerDraft("ok", null, "not a url", null, true, null)));
        assertThrows(IllegalArgumentException.class, () -> service.create(OWNER, null));

        assertEquals(0, recorder.events.size());
    }

    @Test
    void anUpdateKeepsTheSealedHeadersUnlessTheCallerReplacesThem() {
        Recording recorder = new Recording();
        McpServerService service = service(recorder);
        McpServer server = service.create(
                OWNER,
                new McpServerService.ServerDraft(
                        "Production ops",
                        null,
                        "https://mcp.example.com/mcp",
                        Map.of("Authorization", "Bearer secret"),
                        true,
                        null));

        McpServer renamed = service.update(
                OWNER,
                server.id(),
                new McpServerService.ServerDraft(
                        "Production ops v2", null, "https://mcp.example.com/mcp", null, true, null));
        assertEquals("Production ops v2", renamed.name());
        assertEquals(
                server.headersSecret().ciphertext(), renamed.headersSecret().ciphertext());
        assertEquals("mcp.server.update", recorder.events.getLast().action());

        McpServer replaced = service.update(
                OWNER,
                server.id(),
                new McpServerService.ServerDraft(
                        "Production ops v2", null, "https://mcp.example.com/mcp", Map.of("X-Key", "k"), true, null));
        assertTrue(replaced.headersSecret().ciphertext().contains("X-Key"));
        assertFalse(replaced.headersSecret().ciphertext().contains("Bearer secret"));

        McpServer cleared = service.update(
                OWNER,
                server.id(),
                new McpServerService.ServerDraft(
                        "Production ops v2", null, "https://mcp.example.com/mcp", Map.of(), true, null));
        assertNull(cleared.headersSecret());
    }

    @Test
    void aDeleteRemovesTheRowAndSaysSo() {
        Recording recorder = new Recording();
        McpServerService service = service(recorder);
        McpServer server = service.create(
                OWNER,
                new McpServerService.ServerDraft(
                        "Production ops", null, "https://mcp.example.com/mcp", null, true, null));

        service.delete(OWNER, server.id());

        assertThrows(McpServerNotFoundException.class, () -> service.get(OWNER, server.id()));
        assertEquals("mcp.server.delete", recorder.events.getLast().action());
    }

    @Test
    void aMissingServerIsNotFoundRatherThanAnError() {
        McpServerService service = service(new Recording());

        assertThrows(McpServerNotFoundException.class, () -> service.get(OWNER, UUID.randomUUID()));
    }

    @Test
    void anApprovalForAnUnsupportedSchemaIsRefusedWithAStableCode() {
        Recording recorder = new Recording();
        McpServerService service = service(recorder);
        McpServer server = service.create(
                OWNER,
                new McpServerService.ServerDraft(
                        "Production ops", null, "https://mcp.example.com/mcp", null, true, null));
        UUID toolId = UUID.randomUUID();
        recorder.store.putTool(new McpServerTool(
                TENANT,
                server.id(),
                toolId,
                "remote_ref",
                "Uses a reference the model projection cannot resolve",
                "{\"$ref\":\"#/definitions/filter\"}",
                "{\"name\":\"remote_ref\"}",
                "sha-ref",
                "{}",
                true,
                McpServerTool.ReviewStatus.PENDING,
                null,
                null,
                null,
                null,
                AT,
                AT,
                AT));

        int auditedBefore = recorder.events.size();
        assertThrows(
                McpToolSchemaUnsupportedException.class,
                () -> service.review(
                        OWNER,
                        server.id(),
                        toolId,
                        new McpServerService.ReviewDraft("APPROVED", McpServerTool.RiskClass.READ_ONLY)));
        // A refused review writes no audit event: nothing was approved.
        assertEquals(auditedBefore, recorder.events.size());
    }

    @Test
    void aToolIsApprovedOnlyAsReadOnlyAndOnlyAgainstItsCurrentDefinition() {
        Recording recorder = new Recording();
        McpServerService service = service(recorder);
        McpServer server = service.create(
                OWNER,
                new McpServerService.ServerDraft(
                        "Production ops", null, "https://mcp.example.com/mcp", null, true, null));
        UUID toolId = UUID.randomUUID();
        recorder.store.putTool(tool("list_incidents", "sha-1", toolId, server.id()));

        McpServerTool approved = service.review(
                OWNER,
                server.id(),
                toolId,
                new McpServerService.ReviewDraft("APPROVED", McpServerTool.RiskClass.READ_ONLY));
        assertEquals(McpServerTool.ReviewStatus.APPROVED, approved.reviewStatus());
        assertEquals(McpServerTool.RiskClass.READ_ONLY, approved.riskClass());
        assertEquals("sha-1", approved.approvedDefinitionSha256());
        assertEquals("owner-1", approved.approvedBy());
        assertEquals("mcp.server_tool.review", recorder.events.getLast().action());

        McpServerTool blocked =
                service.review(OWNER, server.id(), toolId, new McpServerService.ReviewDraft("BLOCKED", null));
        assertEquals(McpServerTool.ReviewStatus.BLOCKED, blocked.reviewStatus());
        assertNull(blocked.riskClass());

        assertThrows(
                IllegalArgumentException.class,
                () -> service.review(
                        OWNER,
                        server.id(),
                        toolId,
                        new McpServerService.ReviewDraft("APPROVED", McpServerTool.RiskClass.WRITE)));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.review(OWNER, server.id(), toolId, new McpServerService.ReviewDraft("APPROVED", null)));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.review(OWNER, server.id(), toolId, new McpServerService.ReviewDraft("MAYBE", null)));
        assertThrows(
                McpServerNotFoundException.class,
                () -> service.review(
                        OWNER,
                        server.id(),
                        UUID.randomUUID(),
                        new McpServerService.ReviewDraft("APPROVED", McpServerTool.RiskClass.READ_ONLY)));
    }

    @Test
    void managingServersIsTheOwnersJobOnly() {
        McpServerService service = service(new Recording());

        assertThrows(AuthorizationException.class, () -> service.page(OPERATOR, 1, 10, null, null));
        assertThrows(AuthorizationException.class, () -> service.get(OPERATOR, UUID.randomUUID()));
        assertThrows(AuthorizationException.class, () -> service.requireManage(OPERATOR));
        // The operator may use the approved tools; only the observer is refused both.
        service.requireUse(OPERATOR);
        assertThrows(AuthorizationException.class, () -> service.requireManage(OBSERVER));
        assertThrows(AuthorizationException.class, () -> service.requireUse(OBSERVER));
    }

    @Test
    void theToolPageIsReadThroughTheStore() {
        Recording recorder = new Recording();
        McpServerService service = service(recorder);
        McpServer server = service.create(
                OWNER,
                new McpServerService.ServerDraft(
                        "Production ops", null, "https://mcp.example.com/mcp", null, true, null));

        assertEquals(
                0,
                service.tools(OWNER, server.id(), 1, 10, McpServerTool.ReviewStatus.PENDING, true)
                        .total());
    }

    private static McpServerTool tool(String name, String sha, UUID id, UUID serverId) {
        return new McpServerTool(
                TENANT,
                serverId,
                id,
                name,
                "Reads incidents",
                "{\"type\":\"object\",\"properties\":{}}",
                "{\"name\":\"" + name + "\"}",
                sha,
                "{}",
                true,
                McpServerTool.ReviewStatus.PENDING,
                null,
                null,
                null,
                null,
                AT,
                AT,
                AT);
    }

    private static McpServerService service(Recording recorder) {
        return new McpServerService(
                recorder.store,
                new McpServerSecretCipher() {
                    @Override
                    public SealedSecret seal(TenantId tenant, String serverId, String headerJson) {
                        return new SealedSecret("v1|" + tenant.value() + "|" + serverId + "|" + headerJson, 1);
                    }

                    @Override
                    public String open(TenantId tenant, String serverId, SealedSecret secret) {
                        return secret.ciphertext().split("\\|", 4)[3];
                    }
                },
                McpNetworkGuard.strict(),
                new McpToolSchemaPolicy(),
                recorder,
                Clock.fixed(AT, ZoneOffset.UTC));
    }

    /** The audit trail this test watches, and the store the service writes through. */
    static final class Recording implements AuditRecorder {

        private final List<AuditEvent> events = new ArrayList<>();
        final InMemoryMcpServerStore store = new InMemoryMcpServerStore();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
