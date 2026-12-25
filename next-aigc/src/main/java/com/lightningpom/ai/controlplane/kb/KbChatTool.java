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
package com.lightningpom.ai.controlplane.kb;

import com.lightningpom.ai.controlplane.ai.ChatRunContext;
import com.lightningpom.ai.controlplane.ai.ChatTool;
import com.lightningpom.ai.controlplane.mcp.McpSensitiveData;
import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.core.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The built-in read-only {@code kb_search} tool. It never writes, never sees a model API key, and stays in scope. */
public final class KbChatTool implements ChatTool {

    public static final String NAME = "kb_search";
    public static final String SERVER_ID = "builtin";
    public static final String SERVER_NAME = "Knowledge base";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_HITS = 8;
    private static final int MAX_CONTENT_CHARS = 1_000;
    private static final int MAX_OUTPUT_CHARS = 16_384;

    private final KbService kb;
    private final List<UUID> scope;

    public KbChatTool(KbService kb, List<UUID> scope) {
        this.kb = kb;
        this.scope = List.copyOf(scope == null ? List.of() : scope);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "Search the tenant's knowledge base and return the closest document passages. Read-only.";
    }

    @Override
    public String serverId() {
        return SERVER_ID;
    }

    @Override
    public String serverName() {
        return SERVER_NAME;
    }

    @Override
    public boolean builtin() {
        return true;
    }

    @Override
    public Map<String, Object> inputSchema() {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("type", "string");
        query.put("minLength", 1);
        query.put("maxLength", 2000);
        Map<String, Object> datasetId = new LinkedHashMap<>();
        datasetId.put("type", "string");
        Map<String, Object> topK = new LinkedHashMap<>();
        topK.put("type", "integer");
        topK.put("minimum", 1);
        topK.put("maximum", 20);
        Map<String, Object> mode = new LinkedHashMap<>();
        mode.put("type", "string");
        mode.put("enum", List.of("HYBRID", "VECTOR", "FULLTEXT"));
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", query);
        properties.put("datasetId", datasetId);
        properties.put("topK", topK);
        properties.put("mode", mode);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        schema.put("required", List.of("query"));
        schema.put("properties", properties);
        return schema;
    }

    @Override
    public McpToolGateway.McpToolObservation execute(
            Principal caller, String argumentsJson, ChatRunContext run, String callId, int callIndex) {
        long started = System.nanoTime();
        try {
            JsonNode arguments = JSON.readTree(argumentsJson);
            if (arguments == null || !arguments.isObject()) {
                return error("arguments must be a valid JSON object", started);
            }
            String query = arguments.path("query").asString(null);
            if (query == null || query.isBlank() || query.length() > 2000) {
                return error("query must be 1-2000 characters", started);
            }
            int topK = arguments.has("topK") ? arguments.path("topK").asInt() : 5;
            if (topK < 1 || topK > 20) {
                return error("topK must be between 1 and 20", started);
            }
            KbService.Mode mode = KbService.Mode.HYBRID;
            if (arguments.has("mode")) {
                mode = KbService.Mode.valueOf(arguments.path("mode").asString());
            }
            List<UUID> datasetIds = new ArrayList<>(scope);
            if (arguments.has("datasetId") && !arguments.path("datasetId").isNull()) {
                UUID requested = UUID.fromString(arguments.path("datasetId").asString());
                if (!scope.isEmpty() && !scope.contains(requested)) {
                    return error("datasetId is outside the chat's dataset scope", started);
                }
                datasetIds = List.of(requested);
            }
            KbService.SearchView view = kb.retrieve(caller, query, mode, topK, datasetIds, "tool");
            List<Map<String, Object>> hits = new ArrayList<>();
            for (KbService.HitView hit : view.hits()) {
                if (hits.size() >= MAX_HITS) {
                    break;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("rank", hit.rank());
                row.put("documentId", hit.documentId().toString());
                row.put(
                        "datasetId",
                        hit.datasetId() == null ? null : hit.datasetId().toString());
                row.put("title", hit.title());
                row.put("heading", hit.heading());
                row.put("content", clip(hit.content(), MAX_CONTENT_CHARS));
                row.put("score", hit.score());
                row.put("ordinal", hit.ordinal());
                hits.add(row);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("hitCount", hits.size());
            result.put("hits", hits);
            String content = McpSensitiveData.maskExcerpt(JSON.writeValueAsString(result), MAX_OUTPUT_CHARS);
            return new McpToolGateway.McpToolObservation(
                    content,
                    McpSensitiveData.maskExcerpt(content, 2_000),
                    "OK",
                    false,
                    (System.nanoTime() - started) / 1_000_000);
        } catch (JacksonException | IllegalArgumentException | IllegalStateException failure) {
            return error("kb_search arguments were refused", started);
        }
    }

    private static String clip(String value, int maximum) {
        if (value == null) {
            return "";
        }
        return value.length() <= maximum ? value : value.substring(0, maximum);
    }

    private static McpToolGateway.McpToolObservation error(String message, long started) {
        return new McpToolGateway.McpToolObservation(
                "{\"error\":\"" + message + "\"}", message, "ERROR", true, (System.nanoTime() - started) / 1_000_000);
    }
}
