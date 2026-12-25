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

import static com.lightningpom.ai.controlplane.kb.KbTestSupport.dataset;
import static com.lightningpom.ai.controlplane.kb.KbTestSupport.hit;
import static com.lightningpom.ai.controlplane.kb.KbTestSupport.hitWithHeading;
import static com.lightningpom.ai.controlplane.kb.KbTestSupport.owner;
import static com.lightningpom.ai.controlplane.kb.KbTestSupport.service;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.ai.ChatRunContext;
import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.ai.controlplane.mcp.McpToolSchemaPolicy;
import com.lightningpom.ai.core.kb.KbHit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class KbChatToolTest {

    @Test
    void inputSchemaStaysInsideTheSupportedSubset() {
        KbChatTool tool = new KbChatTool(service(new StubKbStore()), List.of());

        Map<String, Object> projected =
                assertDoesNotThrow(() -> new McpToolSchemaPolicy().requireSupported(tool.inputSchema()));

        assertEquals("object", projected.get("type"));
        assertTrue(projected.containsKey("properties"));
    }

    @Test
    void missingOversizedQueryBadTopKAndUnknownModeAreRefused() {
        KbChatTool tool = new KbChatTool(service(new StubKbStore()), List.of());

        assertTrue(execute(tool, "not-json").error());
        assertTrue(execute(tool, "{}").error());
        assertTrue(execute(tool, "{\"query\":\"  \"}").error());
        assertTrue(execute(tool, "{\"query\":\"" + "x".repeat(2_001) + "\"}").error());
        assertTrue(execute(tool, "{\"query\":\"ok\",\"topK\":0}").error());
        assertTrue(execute(tool, "{\"query\":\"ok\",\"topK\":21}").error());
        assertTrue(execute(tool, "{\"query\":\"ok\",\"mode\":\"BOGUS\"}").error());
    }

    @Test
    void rejectsADatasetOutsideTheChatScopeButAcceptsOneInside() {
        UUID inside = UUID.randomUUID();
        UUID outside = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(inside));
        store.dataset(dataset(outside));
        store.hits(List.of(hit(inside, UUID.randomUUID(), "命中", 0, "内容")));
        KbChatTool tool = new KbChatTool(service(store), List.of(inside));

        McpToolGateway.McpToolObservation refused =
                execute(tool, "{\"query\":\"q\",\"datasetId\":\"" + outside + "\"}");
        assertTrue(refused.error());
        assertEquals("ERROR", refused.status());
        assertTrue(refused.outputExcerpt().contains("outside"));

        McpToolGateway.McpToolObservation allowed = execute(tool, "{\"query\":\"q\",\"datasetId\":\"" + inside + "\"}");
        assertFalse(allowed.error());
        assertEquals("OK", allowed.status());
        assertTrue(allowed.content().contains("命中"));

        McpToolGateway.McpToolObservation scoped = execute(tool, "{\"query\":\"q\"}");
        assertFalse(scoped.error(), "omitting datasetId must search the configured scope");
    }

    @Test
    void clipsEachHitAndTheSerializedOutputToTheirBudgets() throws Exception {
        UUID datasetId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(datasetId));
        List<KbHit> hits = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            hits.add(hit(datasetId, documentId, "标题" + i, i, "片段".repeat(600)));
        }
        store.hits(hits);
        KbChatTool tool = new KbChatTool(service(store), List.of(datasetId));

        McpToolGateway.McpToolObservation observation = execute(tool, "{\"query\":\"q\",\"topK\":20}");

        JsonNode rows = new JsonMapper().readTree(observation.content()).path("hits");
        assertEquals(8, rows.size(), "the tool returns at most eight hits");
        for (JsonNode row : rows) {
            assertEquals(1_000, row.path("content").asString().length(), "each hit content is clipped");
        }
        assertTrue(observation.outputExcerpt().contains("[truncated]"), "the excerpt is bounded");
        assertTrue(
                observation.content().length() <= 16_384 + "...[truncated]".length(),
                "the serialized output is bounded");
    }

    @Test
    void serializedOutputIsTruncatedAtItsOwnBudget() {
        UUID datasetId = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(datasetId));
        store.hits(List.of(hitWithHeading(datasetId, UUID.randomUUID(), "标题", "章节".repeat(8_000), "片段".repeat(600))));
        KbChatTool tool = new KbChatTool(service(store), List.of(datasetId));

        McpToolGateway.McpToolObservation observation = execute(tool, "{\"query\":\"q\"}");

        assertTrue(observation.content().endsWith("[truncated]"), "the serialized output is bounded");
        assertEquals(16_384 + "...[truncated]".length(), observation.content().length());
        assertTrue(observation.outputExcerpt().endsWith("[truncated]"), "the excerpt is bounded");
    }

    @Test
    void aRetrievalFailureBecomesAnErrorObservationInsteadOfThrowing() {
        UUID datasetId = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(datasetId));
        store.failure(new IllegalStateException("store down"));
        KbChatTool tool = new KbChatTool(service(store), List.of(datasetId));

        McpToolGateway.McpToolObservation observation = execute(tool, "{\"query\":\"q\"}");

        assertTrue(observation.error());
        assertEquals("ERROR", observation.status());
        assertTrue(observation.outputExcerpt().contains("refused"));
    }

    private static McpToolGateway.McpToolObservation execute(KbChatTool tool, String argumentsJson) {
        return tool.execute(owner(), argumentsJson, new ChatRunContext("run"), "call-1", 1);
    }
}
