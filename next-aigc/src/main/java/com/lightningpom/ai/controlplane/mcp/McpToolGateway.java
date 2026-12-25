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

import com.lightningpom.ai.controlplane.ai.ChatRunContext;
import com.lightningpom.core.security.Principal;
import java.util.List;
import java.util.UUID;

/** The application-facing boundary between model orchestration and tenant-scoped MCP execution. */
public interface McpToolGateway {

    /** Loads only currently enabled, approved and schema-compatible tools. No remote call is required. */
    List<ApprovedMcpTool> loadApproved(Principal caller, List<UUID> serverIds);

    /** Rechecks the server/tool/definition immediately before executing; never retries a call internally. */
    McpToolObservation execute(
            Principal caller,
            ApprovedMcpTool tool,
            String argumentsJson,
            ChatRunContext run,
            String callId,
            int callIndex);

    record ApprovedMcpTool(
            UUID serverId,
            String serverName,
            UUID toolId,
            String remoteName,
            String description,
            java.util.Map<String, Object> inputSchema,
            String definitionSha256) {}

    record McpToolObservation(
            String content, String outputExcerpt, String status, boolean error, long durationMillis) {}
}
