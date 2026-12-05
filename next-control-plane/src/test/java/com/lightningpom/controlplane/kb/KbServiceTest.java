package com.lightningpom.controlplane.kb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.kb.KbChunk;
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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static final class FakeStore implements KbStore {
        private final Map<UUID, KbDocument> documents = new LinkedHashMap<>();
        private final List<KbChunk> chunks = new ArrayList<>();

        @Override
        public PageResult<KbDocument> pageDocuments(TenantId tenant, PageRequest request) {
            return PageResult.of(List.copyOf(documents.values()), documents.size(), request);
        }

        @Override
        public void createDocument(KbDocument document, List<KbChunk> rows) {
            documents.put(document.id(), document);
            chunks.addAll(rows);
        }

        @Override
        public boolean deleteDocument(TenantId tenant, UUID id) {
            chunks.removeIf(chunk -> chunk.documentId().equals(id));
            return documents.remove(id) != null;
        }

        @Override
        public List<KbHit> searchVector(TenantId tenant, float[] query, int limit) {
            return chunks.stream()
                    .map(chunk -> new KbHit(chunk, KbEmbedding.cosine(query, chunk.embedding())))
                    .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<KbHit> searchText(TenantId tenant, String query, int limit) {
            return chunks.stream()
                    .map(chunk -> new KbHit(chunk, KbEmbedding.lexical(query, chunk.content())))
                    .filter(hit -> hit.score() > 0)
                    .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                    .limit(limit)
                    .toList();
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
