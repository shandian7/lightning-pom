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

/** A bounded, secret-masked tool event suitable for the browser and audit-free live trace. */
public record McpToolEvent(
        String callId,
        String serverId,
        String serverName,
        String toolName,
        String status,
        String argumentsMasked,
        String outputExcerptMasked,
        boolean isError,
        long durationMillis) {

    public static McpToolEvent started(
            String callId, String serverId, String serverName, String toolName, String argumentsMasked) {
        return new McpToolEvent(callId, serverId, serverName, toolName, "RUNNING", argumentsMasked, null, false, 0);
    }

    public McpToolEvent finished(String status, String output, boolean error, long millis) {
        return new McpToolEvent(callId, serverId, serverName, toolName, status, argumentsMasked, output, error, millis);
    }
}
