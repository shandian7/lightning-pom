package com.lightningpom.controlplane.kb;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class KbServiceTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    @Test
    void ingestionSplitsEmbedsAndAuditsWithoutEchoingContent() {
        FakeStore store = new FakeStore();
        RecordingAudit audit = new RecordingAudit();
        KbService service = new KbService(
                store,
                new KbHashingEmbedder(),
                audit,
                Clock.fixed(NOW, Clock.systemUTC().getZone()));

        KbService.DocumentView document = service.ingest(
                owner(),
                "备份手册",
                KbSourceType.MANUAL,
                "runbook/backup",
                "备份失败：\n\n先检查磁盘空间是否已满，再检查目标目录权限。\n\n恢复演练：\n\n每季度至少一次。");

        assertEquals("备份手册", document.title());
        assertTrue(document.chunkCount() >= 2);
        assertEquals(1, store.documents.size());
        assertTrue(audit.events.get(0).detail().contains("kind=MANUAL"));
        assertFalse(audit.events.get(0).detail().contains("磁盘"));
    }

    @Test
    void allThreeModesReturnTheRelevantChunkAndTheQueryIsAudited() {
        FakeStore store = new FakeStore();
        RecordingAudit audit = new RecordingAudit();
        KbService service = new KbService(
                store,
                new KbHashingEmbedder(),
                audit,
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
        service.ingest(owner(), "备份手册", KbSourceType.MANUAL, null, "备份失败\n\n先检查磁盘空间是否已满，再检查目标目录权限。\n\n网络\n\n检查防火墙。");

        KbService.SearchView vector = service.search(owner(), "磁盘空间", KbService.Mode.VECTOR, 5);
        KbService.SearchView fulltext = service.search(owner(), "磁盘空间", KbService.Mode.FULLTEXT, 5);
        KbService.SearchView hybrid = service.search(owner(), "磁盘空间", KbService.Mode.HYBRID, 5);

        assertTrue(vector.hitCount() > 0);
        assertTrue(fulltext.hitCount() > 0);
        assertTrue(hybrid.hitCount() > 0);
        assertEquals(1, hybrid.hits().get(0).rank());
        assertTrue(hybrid.hits().get(0).content().contains("磁盘"));
        assertEquals(
                3,
                audit.events.stream()
                        .filter(event -> event.action().equals("kb.query"))
                        .count());
    }

    @Test
    void deleteRemovesOnlyTheTenantsDocument() {
        FakeStore store = new FakeStore();
        KbService service = new KbService(
                store,
                new KbHashingEmbedder(),
                new RecordingAudit(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
        KbService.DocumentView document = service.ingest(owner(), "SOP", KbSourceType.SOP, null, "步骤一。");

        assertTrue(service.delete(owner(), document.id()));
        assertTrue(store.documents.isEmpty());
        assertFalse(service.delete(owner(), document.id()));
    }

    /**
     * The variable store's grant is not the knowledge base's: a custom role written for environment variables
     * is refused on every document route, and the refusal happens before the store is touched.
     */
    @Test
    void aVariablesManagerCannotWriteTheKnowledgeBase() {
        KbService service = new KbService(
                new FakeStore(),
                new KbHashingEmbedder(),
                new RecordingAudit(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
        Set<Action> actions = new LinkedHashSet<>(RoleBasedAuthorizer.grantsOf(Role.OBSERVER));
        actions.add(Action.MANAGE_TENANT_VARIABLES);
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        PermissionSnapshot variablesOnly =
                new PermissionSnapshot(actions, Set.of(), Set.of(), scopes, false, List.of());
        Principal caller = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class,
                () -> PermissionContext.callWith(
                        variablesOnly, () -> service.ingest(caller, "手册", KbSourceType.MANUAL, null, "内容。")));
        // Reading is a separate action now granted to every built-in role, so an observer with a variable
        // grant may list documents but still may not write them.
        assertDoesNotThrow(() ->
                PermissionContext.callWith(variablesOnly, () -> service.page(caller, PageRequest.of(1, 10))));
        assertThrows(
                AuthorizationException.class,
                () -> PermissionContext.callWith(
                        variablesOnly,
                        () -> service.createDataset(caller, new KbService.DatasetBody("x", null, null, null))));
    }

    @Test
    void ingestionRefusesTheBoundaryShapesBeforeTouchingTheStore() {
        FakeStore store = new FakeStore();
        KbService service = new KbService(
                store,
                new KbHashingEmbedder(),
                new RecordingAudit(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()));

        assertThrows(
                IllegalArgumentException.class,
                () -> service.ingest(owner(), "x".repeat(201), KbSourceType.MANUAL, null, "内容。"));
        assertThrows(
                IllegalArgumentException.class, () -> service.ingest(owner(), "  ", KbSourceType.MANUAL, null, "内容。"));
        assertThrows(
                IllegalArgumentException.class, () -> service.ingest(owner(), "标题", KbSourceType.MANUAL, null, "  "));
        assertThrows(IllegalArgumentException.class, () -> service.ingest(owner(), "标题", null, null, "内容。"));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.ingest(owner(), "标题", KbSourceType.MANUAL, "x".repeat(201), "内容。"));
        assertTrue(store.documents.isEmpty(), "a refused document must not reach the store");
    }

    @Test
    void oneTenantsDocumentIsNeitherVisibleNorDeletableFromAnother() {
        FakeStore store = new FakeStore();
        KbService service = new KbService(
                store,
                new KbHashingEmbedder(),
                new RecordingAudit(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
        KbService.DocumentView document = service.ingest(owner(), "只属于 A", KbSourceType.SOP, null, "A 的内容。");

        Principal tenantB =
                new Principal(UUID.randomUUID().toString(), new TenantId(UUID.randomUUID()), Set.of(Role.OWNER));

        assertFalse(service.delete(tenantB, document.id()), "another tenant's id must not delete this document");
        assertEquals(1, store.documents.size(), "the document survived the foreign delete");
        assertEquals(
                0,
                service.search(tenantB, "内容", KbService.Mode.FULLTEXT, 5).hitCount(),
                "a search in another tenant must not return this tenant's chunks");
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static final class FakeStore implements KbStore {
        private final Map<UUID, KbDocument> documents = new LinkedHashMap<>();
        private final Map<UUID, KbDataset> datasets = new LinkedHashMap<>();
        private final List<KbChunk> chunks = new ArrayList<>();

        @Override
        public PageResult<KbDocument> pageDocuments(TenantId tenant, UUID datasetId, PageRequest request) {
            List<KbDocument> mine = documents.values().stream()
                    .filter(document -> document.tenant().equals(tenant))
                    .filter(document -> datasetId == null || datasetId.equals(document.datasetId()))
                    .toList();
            return PageResult.of(mine, mine.size(), request);
        }

        @Override
        public void createDocument(KbDocument document, List<KbChunk> rows) {
            documents.put(document.id(), document);
            chunks.addAll(rows);
        }

        @Override
        public boolean deleteDocument(TenantId tenant, UUID id) {
            KbDocument document = documents.get(id);
            if (document == null || !document.tenant().equals(tenant)) {
                return false;
            }
            chunks.removeIf(chunk -> chunk.documentId().equals(id));
            return documents.remove(id) != null;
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
            if (datasets.containsKey(dataset.id())) {
                return false;
            }
            datasets.put(dataset.id(), dataset);
            return true;
        }

        @Override
        public boolean updateDataset(KbDataset dataset) {
            if (!datasets.containsKey(dataset.id()) || dataset.status() != KbDatasetStatus.ACTIVE) {
                return false;
            }
            datasets.put(dataset.id(), dataset);
            return true;
        }

        @Override
        public boolean archiveDataset(TenantId tenant, UUID id, Instant updatedAt) {
            KbDataset dataset = datasets.get(id);
            if (dataset == null || !dataset.tenant().equals(tenant) || dataset.status() != KbDatasetStatus.ACTIVE) {
                return false;
            }
            datasets.put(
                    id,
                    new KbDataset(
                            dataset.tenant(),
                            dataset.id(),
                            dataset.name(),
                            dataset.description(),
                            dataset.topK(),
                            dataset.scoreThreshold(),
                            KbDatasetStatus.ARCHIVED,
                            dataset.createdBy(),
                            dataset.createdAt(),
                            updatedAt));
            return true;
        }

        @Override
        public List<KbChunk> listChunks(TenantId tenant, UUID documentId) {
            return chunks.stream()
                    .filter(chunk ->
                            chunk.tenant().equals(tenant) && chunk.documentId().equals(documentId))
                    .sorted(Comparator.comparingInt(KbChunk::ordinal))
                    .toList();
        }

        @Override
        public List<KbHit> searchVector(TenantId tenant, List<UUID> datasetIds, float[] query, int limit) {
            return filtered(tenant, datasetIds)
                    .map(chunk -> new KbHit(chunk, KbEmbedding.cosine(query, chunk.embedding())))
                    .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<KbHit> searchText(TenantId tenant, List<UUID> datasetIds, String query, int limit) {
            return filtered(tenant, datasetIds)
                    .map(chunk -> new KbHit(chunk, KbEmbedding.lexical(query, chunk.content())))
                    .filter(hit -> hit.score() > 0)
                    .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                    .limit(limit)
                    .toList();
        }

        private Stream<KbChunk> filtered(TenantId tenant, List<UUID> datasetIds) {
            Set<UUID> allowed = datasetIds == null || datasetIds.isEmpty()
                    ? datasets.values().stream()
                            .filter(dataset -> dataset.tenant().equals(tenant))
                            .filter(dataset -> dataset.status() == KbDatasetStatus.ACTIVE)
                            .map(KbDataset::id)
                            .collect(Collectors.toSet())
                    : Set.copyOf(datasetIds);
            return chunks.stream()
                    .filter(chunk -> chunk.tenant().equals(tenant))
                    .filter(chunk -> allowed.contains(chunk.datasetId()));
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
