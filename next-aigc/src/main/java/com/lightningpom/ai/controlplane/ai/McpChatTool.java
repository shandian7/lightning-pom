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

import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.core.security.Principal;
import java.util.Map;

/** Adapts one approved remote MCP tool to the chat's tool surface. */
public record McpChatTool(McpToolGateway gateway, McpToolGateway.ApprovedMcpTool tool) implements ChatTool {

    @Override
    public String name() {
        return tool.remoteName();
    }

    @Override
    public String description() {
        return tool.description();
    }

    @Override
    public Map<String, Object> inputSchema() {
        return tool.inputSchema();
    }

    @Override
    public String serverId() {
        return tool.serverId().toString();
    }

    @Override
    public String serverName() {
        return tool.serverName();
    }

    @Override
    public McpToolGateway.McpToolObservation execute(
            Principal caller, String argumentsJson, ChatRunContext run, String callId, int callIndex) {
        return gateway.execute(caller, tool, argumentsJson, run, callId, callIndex);
    }
}
