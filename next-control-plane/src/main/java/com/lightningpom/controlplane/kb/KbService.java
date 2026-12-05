package com.lightningpom.controlplane.kb;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.kb.KbChunk;
import com.lightningpom.core.kb.KbDocument;
import com.lightningpom.core.kb.KbEmbedder;
import com.lightningpom.core.kb.KbEmbedding;
import com.lightningpom.core.kb.KbHit;
import com.lightningpom.core.kb.KbSourceType;
import com.lightningpom.core.kb.KbStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Ingestion and the three retrieval modes the test bench compares: vector, full text and hybrid rerank. */
public final class KbService {

    public static final String CREATE_ACTION = "kb.document.create";
    public static final String DELETE_ACTION = "kb.document.delete";
    public static final String QUERY_ACTION = "kb.query";

    public enum Mode {
        VECTOR,
        FULLTEXT,
        HYBRID
    }

    private final KbStore store;
    private final KbEmbedder embedder;
    private final AuditRecorder audit;
    private final Clock clock;

    public KbService(KbStore store, KbEmbedder embedder, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.embedder = embedder;
        // The store's column is fixed at KbEmbedding.DIMENSIONS on every dialect. An embedder that cannot
        // produce that width would write vectors the ranker cannot compare, so the mismatch is refused when
        // the service is built rather than on the first ingest.
        if (embedder.dimensions() != KbEmbedding.DIMENSIONS) {
            throw new IllegalArgumentException(
                    "the knowledge-base embedder must produce " + KbEmbedding.DIMENSIONS + " dimensions");
        }
        this.audit = audit;
        this.clock = clock;
    }

    public PageResult<DocumentView> page(Principal caller, PageRequest request) {
        requireManage(caller);
        PageResult<KbDocument> rows = store.pageDocuments(caller.tenant(), request);
        return PageResult.of(rows.records().stream().map(DocumentView::of).toList(), rows.total(), request);
    }

    public DocumentView ingest(
            Principal caller, String title, KbSourceType sourceType, String sourceRef, String content) {
        requireManage(caller);
        if (title == null || title.isBlank() || title.length() > 200) {
            throw new IllegalArgumentException("a document title is required and at most 200 characters");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("document content is required");
        }
        if (sourceType == null) {
            throw new IllegalArgumentException("a document source type is required");
        }
        if (sourceRef != null && sourceRef.length() > 200) {
            throw new IllegalArgumentException("a source reference is at most 200 characters");
        }
        Instant now = clock.instant();
        UUID documentId = UUID.randomUUID();
        List<KbEmbedding.Split> splits = KbEmbedding.split(title, content);
        if (splits.isEmpty()) {
            throw new IllegalArgumentException("the document produced no chunks");
        }
        List<KbChunk> chunks = new ArrayList<>();
        for (int i = 0; i < splits.size(); i++) {
            KbEmbedding.Split split = splits.get(i);
            chunks.add(new KbChunk(
                    caller.tenant(),
                    UUID.randomUUID(),
                    documentId,
                    title,
                    sourceType,
                    i,
                    split.heading(),
                    split.content(),
                    embedder.embed(caller.tenant(), split.content()),
                    KbEmbedding.tokens(split.content()).size(),
                    now));
        }
        KbDocument document = new KbDocument(
                caller.tenant(), documentId, title, sourceType, sourceRef, chunks.size(), caller.id(), now, now);
        store.createDocument(document, chunks);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                CREATE_ACTION,
                AuditTargets.TENANT,
                AuditDetails.of("subject", title, "kind", sourceType.name(), "count", chunks.size()),
                now));
        return DocumentView.of(document);
    }

    public boolean delete(Principal caller, UUID id) {
        requireManage(caller);
        boolean removed = store.deleteDocument(caller.tenant(), id);
        if (removed) {
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    DELETE_ACTION,
                    AuditTargets.TENANT,
                    AuditDetails.of("subject", id.toString()),
                    clock.instant()));
        }
        return removed;
    }

    public SearchView search(Principal caller, String query, Mode mode, int topK) {
        RoleBasedAuthorizer.require(caller, Action.READ_ASSETS, caller.tenant());
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("a search query is required");
        }
        int limit = Math.min(Math.max(topK, 1), 50);
        long started = System.nanoTime();
        List<KbHit> hits = switch (mode == null ? Mode.HYBRID : mode) {
            case VECTOR -> store.searchVector(caller.tenant(), embedder.embed(caller.tenant(), query), limit);
            case FULLTEXT -> store.searchText(caller.tenant(), query, limit);
            case HYBRID -> hybrid(caller.tenant(), query, limit);
        };
        long tookMillis = (System.nanoTime() - started) / 1_000_000;
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                QUERY_ACTION,
                AuditTargets.TENANT,
                AuditDetails.of(
                        "mode", (mode == null ? Mode.HYBRID : mode).name(), "count", hits.size(), "millis", tookMillis),
                clock.instant()));
        List<HitView> views = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            views.add(HitView.of(hits.get(i), i + 1));
        }
        return new SearchView(mode == null ? Mode.HYBRID : mode, tookMillis, hits.size(), views);
    }

    private List<KbHit> hybrid(TenantId tenant, String query, int limit) {
        float[] vector = embedder.embed(tenant, query);
        Map<UUID, KbChunk> chunks = new LinkedHashMap<>();
        Map<UUID, Double> scores = new LinkedHashMap<>();
        for (KbHit hit : store.searchVector(tenant, vector, limit * 3)) {
            chunks.put(hit.chunk().id(), hit.chunk());
            scores.merge(hit.chunk().id(), 0.65 * hit.score(), Double::sum);
        }
        for (KbHit hit : store.searchText(tenant, query, limit * 3)) {
            chunks.putIfAbsent(hit.chunk().id(), hit.chunk());
            scores.merge(hit.chunk().id(), 0.35 * (hit.score() / (1 + hit.score())), Double::sum);
        }
        return scores.entrySet().stream()
                .map(entry -> new KbHit(chunks.get(entry.getKey()), entry.getValue()))
                .sorted((left, right) -> Double.compare(right.score(), left.score()))
                .limit(limit)
                .toList();
    }

    private static void requireManage(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_TENANT_VARIABLES, caller.tenant());
    }

    public record DocumentView(
            UUID id,
            String title,
            String sourceType,
            String sourceRef,
            int chunkCount,
            String createdBy,
            Instant createdAt,
            Instant updatedAt) {
        static DocumentView of(KbDocument document) {
            return new DocumentView(
                    document.id(),
                    document.title(),
                    document.sourceType().name(),
                    document.sourceRef(),
                    document.chunkCount(),
                    document.createdBy(),
                    document.createdAt(),
                    document.updatedAt());
        }
    }

    public record HitView(
            int rank,
            UUID documentId,
            String title,
            String sourceType,
            String heading,
            String content,
            double score,
            int ordinal) {
        static HitView of(KbHit hit, int rank) {
            KbChunk chunk = hit.chunk();
            return new HitView(
                    rank,
                    chunk.documentId(),
                    chunk.documentTitle(),
                    chunk.sourceType().name(),
                    chunk.heading(),
                    chunk.content(),
                    hit.score(),
                    chunk.ordinal());
        }
    }

    public record SearchView(Mode mode, long tookMillis, int hitCount, List<HitView> hits) {}
}
