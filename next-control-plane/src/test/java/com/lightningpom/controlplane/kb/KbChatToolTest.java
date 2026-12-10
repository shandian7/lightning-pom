package com.lightningpom.controlplane.kb;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.ai.ChatRunContext;
import com.lightningpom.controlplane.mcp.McpToolGateway;
import com.lightningpom.controlplane.mcp.McpToolSchemaPolicy;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.kb.KbChunk;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.kb.KbDocument;
import com.lightningpom.core.kb.KbEmbedding;
import com.lightningpom.core.kb.KbHashingEmbedder;
import com.lightningpom.core.kb.KbHit;
import com.lightningpom.core.kb.KbSourceType;
import com.lightningpom.core.kb.KbStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class KbChatToolTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    @Test
    void inputSchemaStaysInsideTheSupportedSubset() {
        KbChatTool tool = new KbChatTool(service(new FakeStore()), List.of());

        Map<String, Object> projected =
                assertDoesNotThrow(() -> new McpToolSchemaPolicy().requireSupported(tool.inputSchema()));

        assertEquals("object", projected.get("type"));
        assertTrue(projected.containsKey("properties"));
    }

    @Test
    void missingOversizedQueryBadTopKAndUnknownModeAreRefused() {
        KbChatTool tool = new KbChatTool(service(new FakeStore()), List.of());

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
        FakeStore store = new FakeStore();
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
        FakeStore store = new FakeStore();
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
        FakeStore store = new FakeStore();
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
        FakeStore store = new FakeStore();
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

    private static KbDataset dataset(UUID id) {
        return new KbDataset(TENANT, id, "dataset", null, 50, 0.0, KbDatasetStatus.ACTIVE, "owner", NOW, NOW);
    }

    private static KbHit hit(UUID datasetId, UUID documentId, String title, int ordinal, String content) {
        return hitWithHeading(datasetId, documentId, title, null, content);
    }

    private static KbHit hitWithHeading(UUID datasetId, UUID documentId, String title, String heading, String content) {
        KbChunk chunk = new KbChunk(
                TENANT,
                UUID.randomUUID(),
                datasetId,
                documentId,
                title,
                KbSourceType.MANUAL,
                0,
                heading,
                content,
                new float[KbEmbedding.DIMENSIONS],
                1,
                NOW);
        return new KbHit(chunk, 0.9);
    }

    private static KbService service(FakeStore store) {
        return new KbService(
                store,
                new KbHashingEmbedder(),
                new RecordingAudit(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static final class FakeStore implements KbStore {
        private final Map<UUID, KbDataset> datasets = new LinkedHashMap<>();
        private List<KbHit> hits = List.of();
        private RuntimeException failure;

        private void dataset(KbDataset dataset) {
            datasets.put(dataset.id(), dataset);
        }

        private void hits(List<KbHit> value) {
            hits = value;
        }

        private void failure(RuntimeException value) {
            failure = value;
        }

        @Override
        public PageResult<KbDocument> pageDocuments(TenantId tenant, UUID datasetId, PageRequest request) {
            return PageResult.of(List.of(), 0, request);
        }

        @Override
        public void createDocument(KbDocument document, List<KbChunk> rows) {}

        @Override
        public boolean deleteDocument(TenantId tenant, UUID id) {
            return false;
        }

        @Override
        public List<KbDataset> listDatasets(TenantId tenant, KbDatasetStatus status) {
            return datasets.values().stream()
                    .filter(dataset -> dataset.tenant().equals(tenant))
                    .filter(dataset -> status == null || dataset.status() == status)
                    .toList();
        }

        @Override
        public Optional<KbDataset> findDataset(TenantId tenant, UUID id) {
            KbDataset dataset = datasets.get(id);
            return dataset != null && dataset.tenant().equals(tenant) ? Optional.of(dataset) : Optional.empty();
        }

        @Override
        public void createDataset(KbDataset dataset) {
            datasets.put(dataset.id(), dataset);
        }

        @Override
        public boolean createDatasetIfAbsent(KbDataset dataset) {
            return datasets.putIfAbsent(dataset.id(), dataset) == null;
        }

        @Override
        public boolean updateDataset(KbDataset dataset) {
            return false;
        }

        @Override
        public boolean archiveDataset(TenantId tenant, UUID id, Instant updatedAt) {
            return false;
        }

        @Override
        public List<KbChunk> listChunks(TenantId tenant, UUID documentId) {
            return List.of();
        }

        @Override
        public List<KbHit> searchVector(TenantId tenant, List<UUID> datasetIds, float[] query, int limit) {
            if (failure != null) {
                throw failure;
            }
            return hits;
        }

        @Override
        public List<KbHit> searchText(TenantId tenant, List<UUID> datasetIds, String query, int limit) {
            if (failure != null) {
                throw failure;
            }
            return hits;
        }
    }

    private static final class RecordingAudit implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
