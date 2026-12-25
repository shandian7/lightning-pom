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
package com.lightningpom.ai.controlplane.api.groups;

import java.util.List;
import java.util.UUID;

public final class McpServerControllerViewGroups {

    private McpServerControllerViewGroups() {}

    public record McpServerViewIdentity(
            UUID id,
            String name,
            String description,
            String transport,
            String url,
            boolean enabled,
            int requestTimeoutMillis) {}

    public record McpServerViewAuth(boolean hasHeaders, List<String> headerNames) {}

    public record McpServerViewAudit(
            String createdBy, long createdAtEpochMillis, String updatedBy, long updatedAtEpochMillis) {}

    public record McpServerViewToolCounts(
            int totalToolCount, int approvedToolCount, int pendingToolCount, int missingToolCount) {}

    public record McpToolViewIdentity(UUID id, UUID serverId, String toolName, String description) {}

    public record McpToolViewSchema(
            Object inputSchema,
            Object definition,
            String definitionJson,
            String definitionSha256,
            Object annotations,
            boolean present) {}

    public record McpToolViewReview(
            String reviewStatus,
            String riskClass,
            String approvedDefinitionSha256,
            String approvedBy,
            Long approvedAtEpochMillis) {}

    public record McpToolViewTiming(long lastSeenAtEpochMillis, long createdAtEpochMillis, long updatedAtEpochMillis) {}
}
