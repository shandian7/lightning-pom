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
package com.lightningpom.ai.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AiToolChatServiceTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Principal CALLER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final AiService.EffectiveConfig MODEL = new AiService.EffectiveConfig(
            "model", "http://localhost", "key", false, "PROVIDER", UUID.randomUUID(), null, "p", "m", "CHAT");

    private final AiService ai = mock(AiService.class);
    private final McpToolGateway gateway = mock(McpToolGateway.class);
    private final AiToolLoop loop = mock(AiToolLoop.class);
    private final AiToolChatService service = new AiToolChatService(ai, gateway, loop);

    @Test
    void oneBuiltinToolIsEnoughWithoutAnyRemoteServer() {
        when(ai.resolveToolChat(CALLER, "model")).thenReturn(MODEL);
        BuiltinTool builtin = new BuiltinTool("kb_search");

        AiToolChatService.Prepared prepared = service.prepare(CALLER, "model", List.of(), List.of(builtin), false);

        assertEquals(MODEL, prepared.model());
        assertEquals(1, prepared.tools().size());
        assertSame(builtin, prepared.tools().getFirst());
    }

    @Test
    void oneRemoteAndOneBuiltinToolAreBothPrepared() {
        when(ai.resolveToolChat(CALLER, "model")).thenReturn(MODEL);
        UUID serverId = UUID.randomUUID();
        when(gateway.loadApproved(CALLER, List.of(serverId))).thenReturn(List.of(approved(serverId)));
        BuiltinTool builtin = new BuiltinTool("kb_search");

        AiToolChatService.Prepared prepared =
                service.prepare(CALLER, "model", List.of(serverId), List.of(builtin), false);

        assertEquals(2, prepared.tools().size());
        assertTrue(prepared.tools().getFirst() instanceof McpChatTool);
        assertEquals("remote", prepared.tools().getFirst().name());
        assertSame(builtin, prepared.tools().get(1));
    }

    @Test
    void twoRemoteServersAreRefused() {
        AiToolChatException failure = assertThrows(
                AiToolChatException.class,
                () -> service.prepare(
                        CALLER, "model", List.of(UUID.randomUUID(), UUID.randomUUID()), List.of(), false));

        assertEquals("MCP_SERVER_LIMIT", failure.code());
    }

    @Test
    void structuredAnswersCannotBeCombinedWithTools() {
        AiToolChatException failure = assertThrows(
                AiToolChatException.class,
                () -> service.prepare(CALLER, "model", List.of(), List.of(new BuiltinTool("kb_search")), true));

        assertEquals("STRUCTURED_WITH_TOOLS_UNSUPPORTED", failure.code());
    }

    @Test
    void moreThanFiftySelectedToolsAreRefused() {
        List<ChatTool> tools = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tools.add(new BuiltinTool("builtin_" + i));
        }

        AiToolChatException failure = assertThrows(
                AiToolChatException.class, () -> service.prepare(CALLER, "model", List.of(), tools, false));

        assertEquals("TOO_MANY_APPROVED_MCP_TOOLS", failure.code());
    }

    @Test
    void neitherServersNorBuiltinsIsARefusal() {
        AiToolChatException failure = assertThrows(
                AiToolChatException.class, () -> service.prepare(CALLER, "model", List.of(), List.of(), false));

        assertEquals("TOOL_SELECTION_REQUIRED", failure.code());
    }

    @Test
    void theLegacyOverloadStillRequiresAtLeastOneServer() {
        AiToolChatException failure =
                assertThrows(AiToolChatException.class, () -> service.prepare(CALLER, "model", List.of(), false));

        assertEquals("MCP_SERVER_REQUIRED", failure.code());
    }

    private static McpToolGateway.ApprovedMcpTool approved(UUID serverId) {
        return new McpToolGateway.ApprovedMcpTool(
                serverId,
                "server",
                UUID.randomUUID(),
                "remote",
                "description",
                Map.of("type", "object", "properties", Map.of()),
                "hash");
    }

    private static final class BuiltinTool implements ChatTool {
        private final String name;

        private BuiltinTool(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String description() {
            return "built-in tool";
        }

        @Override
        public Map<String, Object> inputSchema() {
            return Map.of("type", "object", "properties", Map.of());
        }

        @Override
        public String serverId() {
            return "builtin";
        }

        @Override
        public String serverName() {
            return "Knowledge base";
        }

        @Override
        public boolean builtin() {
            return true;
        }

        @Override
        public McpToolGateway.McpToolObservation execute(
                Principal caller, String argumentsJson, ChatRunContext run, String callId, int callIndex) {
            return new McpToolGateway.McpToolObservation("{\"ok\":true}", "ok", "OK", false, 0);
        }
    }
}
