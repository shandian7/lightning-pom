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
package com.lightningpom.ai.controlplane.mcp.client;

/**
 * Normalized tool output. {@code text} is model-facing and already truncated; {@code excerptMasked}
 * is suitable for a bounded SSE display after recursive key masking. Structured content is kept as
 * an opaque JSON-safe map and is never treated as instructions.
 */
public record McpToolResult(
        String text,
        String excerptMasked,
        Object structuredContent,
        boolean error,
        boolean truncated,
        String rpcErrorCode) {

    public static McpToolResult failure(String safeCode, String text) {
        return new McpToolResult(text, text, null, true, false, safeCode);
    }
}
