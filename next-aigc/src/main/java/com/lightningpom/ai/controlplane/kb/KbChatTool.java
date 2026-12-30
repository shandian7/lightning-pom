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
            Arguments arguments = parse(JSON.readTree(argumentsJson));
            return observation(caller, arguments, started);
        } catch (ArgumentRefused refused) {
            return error(refused.getMessage(), started);
        } catch (JacksonException | IllegalArgumentException | IllegalStateException failure) {
            return error("kb_search arguments were refused", started);
        }
    }

    /** Validates the tool arguments in the same order the inline checks used to run, each keeping its own message. */
    private Arguments parse(JsonNode arguments) {
        if (arguments == null || !arguments.isObject()) {
            throw new ArgumentRefused("arguments must be a valid JSON object");
        }
        String query = arguments.path("query").asString(null);
        if (query == null || query.isBlank() || query.length() > 2000) {
            throw new ArgumentRefused("query must be 1-2000 characters");
        }
        int topK = arguments.has("topK") ? arguments.path("topK").asInt() : 5;
        if (topK < 1 || topK > 20) {
            throw new ArgumentRefused("topK must be between 1 and 20");
        }
        return new Arguments(query, topK, mode(arguments), datasetIds(arguments));
    }

    private McpToolGateway.McpToolObservation observation(Principal caller, Arguments arguments, long started) {
        KbService.SearchView view = kb.retrieve(
                caller, arguments.query(), arguments.mode(), arguments.topK(), arguments.datasetIds(), "tool");
        List<Map<String, Object>> hits = rows(view.hits());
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
    }

    private static List<Map<String, Object>> rows(List<KbService.HitView> hits) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (KbService.HitView hit : hits) {
            if (rows.size() >= MAX_HITS) {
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
            rows.add(row);
        }
        return rows;
    }

    private static KbService.Mode mode(JsonNode arguments) {
        if (!arguments.has("mode")) {
            return KbService.Mode.HYBRID;
        }
        try {
            return KbService.Mode.valueOf(arguments.path("mode").asString());
        } catch (IllegalArgumentException refused) {
            throw new ArgumentRefused("kb_search arguments were refused");
        }
    }

    private List<UUID> datasetIds(JsonNode arguments) {
        List<UUID> datasetIds = new ArrayList<>(scope);
        if (arguments.has("datasetId") && !arguments.path("datasetId").isNull()) {
            final UUID requested;
            try {
                requested = UUID.fromString(arguments.path("datasetId").asString());
            } catch (IllegalArgumentException refused) {
                throw new ArgumentRefused("kb_search arguments were refused");
            }
            if (!scope.isEmpty() && !scope.contains(requested)) {
                throw new ArgumentRefused("datasetId is outside the chat's dataset scope");
            }
            datasetIds = List.of(requested);
        }
        return datasetIds;
    }

    private record Arguments(String query, int topK, KbService.Mode mode, List<UUID> datasetIds) {}

    /** A refusal whose message is the one the caller sees, rather than the generic argument-failure wording. */
    private static final class ArgumentRefused extends IllegalArgumentException {

        private static final long serialVersionUID = 1L;

        ArgumentRefused(String message) {
            super(message);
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
