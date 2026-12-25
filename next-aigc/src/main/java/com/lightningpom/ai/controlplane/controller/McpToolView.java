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

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.ai.controlplane.api.groups.McpServerControllerViewGroups.McpToolViewIdentity;
import com.lightningpom.ai.controlplane.api.groups.McpServerControllerViewGroups.McpToolViewReview;
import com.lightningpom.ai.controlplane.api.groups.McpServerControllerViewGroups.McpToolViewSchema;
import com.lightningpom.ai.controlplane.api.groups.McpServerControllerViewGroups.McpToolViewTiming;
import com.lightningpom.ai.core.mcp.McpServerTool;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import tools.jackson.core.JacksonException;

@SuppressWarnings("PMD.ExcessiveParameterList")
public record McpToolView(
        @JsonUnwrapped McpToolViewIdentity identity,
        @JsonUnwrapped McpToolViewSchema schema,
        @JsonUnwrapped McpToolViewReview review,
        @JsonUnwrapped McpToolViewTiming timing) {
    public McpToolView(
            UUID id,
            UUID serverId,
            String toolName,
            String description,
            Object inputSchema,
            Object definition,
            String definitionJson,
            String definitionSha256,
            Object annotations,
            boolean present,
            String reviewStatus,
            String riskClass,
            String approvedDefinitionSha256,
            String approvedBy,
            Long approvedAtEpochMillis,
            long lastSeenAtEpochMillis,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {
        this(
                new McpToolViewIdentity(id, serverId, toolName, description),
                new McpToolViewSchema(inputSchema, definition, definitionJson, definitionSha256, annotations, present),
                new McpToolViewReview(
                        reviewStatus, riskClass, approvedDefinitionSha256, approvedBy, approvedAtEpochMillis),
                new McpToolViewTiming(lastSeenAtEpochMillis, createdAtEpochMillis, updatedAtEpochMillis));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID serverId() {
        return identity.serverId();
    }

    public String toolName() {
        return identity.toolName();
    }

    public String description() {
        return identity.description();
    }

    public Object inputSchema() {
        return schema.inputSchema();
    }

    public Object definition() {
        return schema.definition();
    }

    public String definitionJson() {
        return schema.definitionJson();
    }

    public String definitionSha256() {
        return schema.definitionSha256();
    }

    public Object annotations() {
        return schema.annotations();
    }

    public boolean present() {
        return schema.present();
    }

    public String reviewStatus() {
        return review.reviewStatus();
    }

    public String riskClass() {
        return review.riskClass();
    }

    public String approvedDefinitionSha256() {
        return review.approvedDefinitionSha256();
    }

    public String approvedBy() {
        return review.approvedBy();
    }

    public Long approvedAtEpochMillis() {
        return review.approvedAtEpochMillis();
    }

    public long lastSeenAtEpochMillis() {
        return timing.lastSeenAtEpochMillis();
    }

    public long createdAtEpochMillis() {
        return timing.createdAtEpochMillis();
    }

    public long updatedAtEpochMillis() {
        return timing.updatedAtEpochMillis();
    }

    static McpToolView of(McpServerTool tool) {
        return new McpToolView(
                tool.id(),
                tool.serverId(),
                tool.name(),
                tool.description(),
                parse(tool.inputSchemaJson()),
                parse(tool.definitionJson()),
                tool.definitionJson(),
                tool.definitionSha256(),
                parse(tool.annotationsJson()),
                tool.present(),
                tool.reviewStatus().name(),
                tool.riskClass() == null ? null : tool.riskClass().name(),
                tool.approvedDefinitionSha256(),
                tool.approvedBy(),
                epoch(tool.approvedAt()),
                tool.lastSeenAt().toEpochMilli(),
                tool.createdAt().toEpochMilli(),
                tool.updatedAt().toEpochMilli());
    }

    private static Object parse(String json) {
        try {
            return com.lightningpom.ai.controlplane.mcp.McpJson.read(json, Object.class);
        } catch (JacksonException failure) {
            return Map.of();
        }
    }

    private static Long epoch(Instant value) {
        return value == null ? null : value.toEpochMilli();
    }
}
