package com.lightningpom.controlplane.kb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.ai.AiChatMessage;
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

class KbRagServiceTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    @Test
    void prependsOneSystemKnowledgeMessageOnAHit() {
        UUID datasetId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        FakeStore store = new FakeStore();
        store.dataset(dataset(datasetId));
        store.hits(List.of(hit(datasetId, documentId, "备份手册", 0, "先检查磁盘空间是否已满")));
        KbRagService rag = new KbRagService(service(store));
        List<AiChatMessage> original =
                List.of(new AiChatMessage("system", "既有系统消息"), new AiChatMessage("user", "磁盘空间"));

        KbRagService.Injection injection = rag.inject(owner(), List.of(datasetId), original);

        assertEquals(3, injection.messages().size());
        assertEquals("system", injection.messages().getFirst().role());
        assertTrue(injection.messages().getFirst().content().contains("知识片段"));
        assertTrue(injection.messages().getFirst().content().contains("磁盘空间"));
        assertEquals(
                original, injection.messages().subList(1, injection.messages().size()));
        assertEquals("INJECT", injection.trace().stage());
        assertEquals("OK", injection.trace().status());
        assertEquals("sources=1", injection.trace().detail());
        assertEquals(1, injection.sources().size());
        assertEquals(documentId, injection.sources().getFirst().documentId());
        assertEquals(datasetId, injection.sources().getFirst().datasetId());
        assertEquals("备份手册", injection.sources().getFirst().documentTitle());
    }

    @Test
    void anEmptyResultKeepsTheConversationAndTracesEmpty() {
        UUID datasetId = UUID.randomUUID();
        FakeStore store = new FakeStore();
        store.dataset(dataset(datasetId));
        store.hits(List.of());
        KbRagService rag = new KbRagService(service(store));
        List<AiChatMessage> original = List.of(new AiChatMessage("user", "nothing here"));

        KbRagService.Injection injection = rag.inject(owner(), List.of(datasetId), original);

        assertEquals(original, injection.messages());
        assertTrue(injection.sources().isEmpty());
        assertEquals("RETRIEVE", injection.trace().stage());
        assertEquals("EMPTY", injection.trace().status());
    }

    @Test
    void aRetrievalFailureDegradesToAFailedTraceWithoutThrowing() {
        UUID datasetId = UUID.randomUUID();
        FakeStore store = new FakeStore();
        store.dataset(dataset(datasetId));
        store.failure(new IllegalStateException("store down"));
        KbRagService rag = new KbRagService(service(store));
        List<AiChatMessage> original = List.of(new AiChatMessage("user", "磁盘空间"));

        KbRagService.Injection injection = rag.inject(owner(), List.of(datasetId), original);

        assertEquals(original, injection.messages());
        assertTrue(injection.sources().isEmpty());
        assertEquals("RETRIEVE", injection.trace().stage());
        assertEquals("FAILED", injection.trace().status());
        assertEquals("IllegalStateException", injection.trace().detail());
    }

    @Test
    void capsSourcesAtEightAndClipsEachFragment() {
        UUID datasetId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        FakeStore store = new FakeStore();
        store.dataset(dataset(datasetId));
        List<KbHit> hits = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            hits.add(hit(datasetId, documentId, "手册", i, "x".repeat(700)));
        }
        store.hits(hits);
        KbRagService rag = new KbRagService(service(store));

        KbRagService.Injection injection =
                rag.inject(owner(), List.of(datasetId), List.of(new AiChatMessage("user", "q")));

        assertEquals(8, injection.sources().size());
        List<String> fragments =
                fragmentContents(injection.messages().getFirst().content());
        assertEquals(8, fragments.size());
        assertTrue(fragments.stream().allMatch(content -> content.length() <= 1_000));
        assertEquals(5_600, fragments.stream().mapToInt(String::length).sum());
    }

    @Test
    void capsTheTotalFragmentCharsAtSixThousand() {
        UUID datasetId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        FakeStore store = new FakeStore();
        store.dataset(dataset(datasetId));
        List<KbHit> hits = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            hits.add(hit(datasetId, documentId, "手册", i, "y".repeat(1_200)));
        }
        store.hits(hits);
        KbRagService rag = new KbRagService(service(store));

        KbRagService.Injection injection =
                rag.inject(owner(), List.of(datasetId), List.of(new AiChatMessage("user", "q")));

        assertEquals(6, injection.sources().size(), "the seventh fragment would cross the total budget");
        List<String> fragments =
                fragmentContents(injection.messages().getFirst().content());
        assertEquals(6, fragments.size());
        assertTrue(fragments.stream().allMatch(content -> content.length() == 1_000));
        assertEquals(6_000, fragments.stream().mapToInt(String::length).sum());
    }

    private static List<String> fragmentContents(String system) {
        String[] parts = system.split("【知识片段 ");
        List<String> contents = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            String content = part.substring(part.indexOf("\n内容：") + "\n内容：".length());
            while (content.endsWith("\n")) {
                content = content.substring(0, content.length() - 1);
            }
            contents.add(content);
        }
        return contents;
    }

    private static KbDataset dataset(UUID id) {
        return new KbDataset(TENANT, id, "dataset", null, 50, 0.0, KbDatasetStatus.ACTIVE, "owner", NOW, NOW);
    }

    private static KbHit hit(UUID datasetId, UUID documentId, String title, int ordinal, String content) {
        KbChunk chunk = new KbChunk(
                TENANT,
                UUID.randomUUID(),
                datasetId,
                documentId,
                title,
                KbSourceType.MANUAL,
                ordinal,
                null,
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
