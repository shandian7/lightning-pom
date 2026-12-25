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

import com.lightningpom.ai.controlplane.mcp.McpToolEvent;
import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.core.security.Principal;
import java.util.Map;

/**
 * One tool the model may call in a chat run. Remote MCP tools adapt an approved catalogue row; built-in tools such
 * as {@code kb_search} implement the same surface without pretending to be an MCP server row.
 */
public interface ChatTool {

    String name();

    String description();

    Map<String, Object> inputSchema();

    String serverId();

    String serverName();

    default boolean builtin() {
        return false;
    }

    McpToolGateway.McpToolObservation execute(
            Principal caller, String argumentsJson, ChatRunContext run, String callId, int callIndex);

    /** Build the event payload a tool start/result carries on SSE. */
    default McpToolEvent event(
            String callId, String status, String arguments, McpToolGateway.McpToolObservation observation) {
        return new McpToolEvent(
                callId,
                serverId(),
                serverName(),
                name(),
                status,
                arguments,
                observation.outputExcerpt(),
                observation.error(),
                observation.durationMillis());
    }
}
