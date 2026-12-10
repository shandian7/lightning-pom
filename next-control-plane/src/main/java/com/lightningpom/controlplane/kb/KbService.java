package com.lightningpom.controlplane.kb;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.kb.KbChunk;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Ingestion, dataset management and the three retrieval modes the test bench compares. */
public final class KbService {

    public static final String CREATE_ACTION = "kb.document.create";
    public static final String DELETE_ACTION = "kb.document.delete";
    public static final String QUERY_ACTION = "kb.query";
    public static final String DATASET_CREATE_ACTION = "kb.dataset.create";
    public static final String DATASET_UPDATE_ACTION = "kb.dataset.update";
    public static final String DATASET_DELETE_ACTION = "kb.dataset.delete";

    public static final UUID DEFAULT_DATASET_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    public enum Mode {
        VECTOR,
        FULLTEXT,
        HYBRID
    }

    private static final double VECTOR_WEIGHT = 0.65;
    private static final double TEXT_WEIGHT = 0.35;
    private static final int MAX_CONTENT_CHARS = 1_048_576;
    private static final int MAX_HITS = 50;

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

    // ---------------------------------------------------------------- documents

    public PageResult<DocumentView> page(Principal caller, PageRequest request) {
        return page(caller, request, null);
    }

    public PageResult<DocumentView> page(Principal caller, PageRequest request, UUID datasetId) {
        requireRead(caller);
        if (datasetId != null) {
            requireDataset(caller, datasetId);
        }
        PageResult<KbDocument> rows = store.pageDocuments(caller.tenant(), datasetId, request);
        return PageResult.of(rows.records().stream().map(DocumentView::of).toList(), rows.total(), request);
    }

    public DocumentView ingest(
            Principal caller, String title, KbSourceType sourceType, String sourceRef, String content) {
        return ingest(caller, null, title, sourceType, sourceRef, content);
    }

    public DocumentView ingest(
            Principal caller, UUID datasetId, String title, KbSourceType sourceType, String sourceRef, String content) {
        requireManage(caller);
        KbDataset dataset = datasetId == null ? ensureDefaultDataset(caller) : requireDataset(caller, datasetId);
        if (title == null || title.isBlank() || title.length() > 200) {
            throw new IllegalArgumentException("a document title is required and at most 200 characters");
        }
        if (content == null || content.isBlank() || content.length() > MAX_CONTENT_CHARS) {
            throw new IllegalArgumentException("document content is required and at most 1 MiB");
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
                    dataset.id(),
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
                caller.tenant(),
                documentId,
                dataset.id(),
                title,
                sourceType,
                sourceRef,
                chunks.size(),
                caller.id(),
                now,
                now);
        store.createDocument(document, chunks);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                CREATE_ACTION,
                AuditTargets.TENANT,
                AuditDetails.of(
                        "subject", title,
                        "kind", sourceType.name(),
                        "count", chunks.size(),
                        "datasetId", dataset.id().toString()),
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

    public List<ChunkView> chunks(Principal caller, UUID documentId) {
        requireRead(caller);
        return store.listChunks(caller.tenant(), documentId).stream()
                .map(ChunkView::of)
                .toList();
    }

    // ---------------------------------------------------------------- datasets

    public List<DatasetView> datasets(Principal caller, KbDatasetStatus status) {
        requireRead(caller);
        // A blank status is the management page's first view: only live datasets. ARCHIVED stays
        // reachable through an explicit ?status=ARCHIVED so archiving never hides a row by accident.
        KbDatasetStatus effective = status == null ? KbDatasetStatus.ACTIVE : status;
        return store.listDatasets(caller.tenant(), effective).stream()
                .map(DatasetView::of)
                .toList();
    }

    public DatasetView createDataset(Principal caller, DatasetBody body) {
        requireManage(caller);
        validateDataset(body);
        Instant now = clock.instant();
        KbDataset dataset = new KbDataset(
                caller.tenant(),
                UUID.randomUUID(),
                body.name().trim(),
                body.description(),
                body.topK() == null ? 5 : body.topK(),
                body.scoreThreshold() == null ? 0.30 : body.scoreThreshold(),
                KbDatasetStatus.ACTIVE,
                caller.id(),
                now,
                now);
        store.createDataset(dataset);
        auditDataset(caller, DATASET_CREATE_ACTION, dataset, now);
        return DatasetView.of(dataset);
    }

    public DatasetView updateDataset(Principal caller, UUID id, DatasetBody body) {
        requireManage(caller);
        validateDataset(body);
        KbDataset existing = requireDataset(caller, id);
        if (existing.status() != KbDatasetStatus.ACTIVE) {
            throw new IllegalArgumentException("an archived dataset cannot be updated");
        }
        Instant now = clock.instant();
        KbDataset updated = new KbDataset(
                existing.tenant(),
                existing.id(),
                body.name().trim(),
                body.description(),
                body.topK() == null ? 5 : body.topK(),
                body.scoreThreshold() == null ? 0.30 : body.scoreThreshold(),
                KbDatasetStatus.ACTIVE,
                existing.createdBy(),
                existing.createdAt(),
                now);
        if (!store.updateDataset(updated)) {
            throw new IllegalArgumentException("the dataset could not be updated");
        }
        auditDataset(caller, DATASET_UPDATE_ACTION, updated, now);
        return DatasetView.of(updated);
    }

    public void archiveDataset(Principal caller, UUID id) {
        requireManage(caller);
        if (DEFAULT_DATASET_ID.equals(id)) {
            throw new IllegalArgumentException("the default dataset cannot be archived");
        }
        KbDataset existing = requireDataset(caller, id);
        if (existing.status() != KbDatasetStatus.ACTIVE) {
            throw new IllegalArgumentException("the dataset is already archived");
        }
        Instant now = clock.instant();
        if (!store.archiveDataset(caller.tenant(), id, now)) {
            throw new IllegalArgumentException("the dataset could not be archived");
        }
        auditDataset(caller, DATASET_DELETE_ACTION, existing, now);
    }

    private void auditDataset(Principal caller, String action, KbDataset dataset, Instant now) {
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                action,
                AuditTargets.TENANT,
                AuditDetails.of("subject", dataset.id().toString(), "name", dataset.name()),
                now));
    }

    private KbDataset ensureDefaultDataset(Principal caller) {
        return store.findDataset(caller.tenant(), DEFAULT_DATASET_ID).orElseGet(() -> {
            Instant now = clock.instant();
            KbDataset dataset = new KbDataset(
                    caller.tenant(),
                    DEFAULT_DATASET_ID,
                    "Default",
                    null,
                    5,
                    0.30,
                    KbDatasetStatus.ACTIVE,
                    caller.id(),
                    now,
                    now);
            store.createDatasetIfAbsent(dataset);
            return store.findDataset(caller.tenant(), DEFAULT_DATASET_ID)
                    .orElseThrow(() -> new IllegalStateException("the default dataset could not be created"));
        });
    }

    private KbDataset requireDataset(Principal caller, UUID id) {
        return store.findDataset(caller.tenant(), id)
                .filter(dataset -> dataset.status() == KbDatasetStatus.ACTIVE)
                .orElseThrow(() -> new IllegalArgumentException("the dataset does not exist or is archived"));
    }

    private static void validateDataset(DatasetBody body) {
        if (body == null
                || body.name() == null
                || body.name().isBlank()
                || body.name().length() > 200) {
            throw new IllegalArgumentException("a dataset name is required and at most 200 characters");
        }
        if (body.description() != null && body.description().length() > 500) {
            throw new IllegalArgumentException("a dataset description is at most 500 characters");
        }
        int topK = body.topK() == null ? 5 : body.topK();
        double threshold = body.scoreThreshold() == null ? 0.30 : body.scoreThreshold();
        if (topK < 1 || topK > 50) {
            throw new IllegalArgumentException("topK must be between 1 and 50");
        }
        if (threshold < 0 || threshold > 1) {
            throw new IllegalArgumentException("scoreThreshold must be between 0 and 1");
        }
    }

    // ---------------------------------------------------------------- retrieval

    public SearchView search(Principal caller, String query, Mode mode, int topK) {
        return search(caller, query, mode, topK, null);
    }

    public SearchView search(Principal caller, String query, Mode mode, int topK, UUID datasetId) {
        return retrieve(
                caller,
                query,
                mode,
                datasetId == null ? null : topK,
                datasetId == null ? null : List.of(datasetId),
                "bench");
    }

    public SearchView retrieve(
            Principal caller, String query, Mode mode, Integer topK, List<UUID> datasetIds, String source) {
        requireRead(caller);
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("a search query is required");
        }
        long started = System.nanoTime();
        List<UUID> resolved = resolveDatasetIds(caller, datasetIds);
        Map<UUID, KbDataset> datasets = new LinkedHashMap<>();
        for (UUID id : resolved) {
            datasets.put(id, requireDataset(caller, id));
        }
        int limit = topK == null ? MAX_HITS : Math.min(Math.max(topK, 1), MAX_HITS);
        List<KbHit> hits =
                retrieveHits(caller, query, mode == null ? Mode.HYBRID : mode, resolved, datasets, limit, topK == null);
        long tookMillis = (System.nanoTime() - started) / 1_000_000;
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                QUERY_ACTION,
                AuditTargets.TENANT,
                AuditDetails.of(
                        "mode", (mode == null ? Mode.HYBRID : mode).name(),
                        "count", hits.size(),
                        "millis", tookMillis,
                        "source", source,
                        "datasets", resolved.size()),
                clock.instant()));
        List<HitView> views = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            views.add(HitView.of(hits.get(i), i + 1));
        }
        return new SearchView(mode == null ? Mode.HYBRID : mode, tookMillis, hits.size(), views);
    }

    private List<UUID> resolveDatasetIds(Principal caller, List<UUID> datasetIds) {
        if (datasetIds == null || datasetIds.isEmpty()) {
            return store.listDatasets(caller.tenant(), KbDatasetStatus.ACTIVE).stream()
                    .map(KbDataset::id)
                    .toList();
        }
        return new ArrayList<>(new LinkedHashSet<>(datasetIds));
    }

    private List<KbHit> retrieveHits(
            Principal caller,
            String query,
            Mode mode,
            List<UUID> datasetIds,
            Map<UUID, KbDataset> datasets,
            int limit,
            boolean perDatasetLimit) {
        List<KbHit> candidates = switch (mode) {
            case VECTOR ->
                store.searchVector(caller.tenant(), datasetIds, embedder.embed(caller.tenant(), query), limit * 3);
            case FULLTEXT -> store.searchText(caller.tenant(), datasetIds, query, limit * 3);
            case HYBRID -> hybrid(caller.tenant(), datasetIds, query, limit * 3);
        };
        List<KbHit> filtered = candidates.stream()
                .filter(hit -> hit.chunk().datasetId() != null)
                .filter(hit -> {
                    KbDataset dataset = datasets.get(hit.chunk().datasetId());
                    return dataset != null && hit.score() >= dataset.scoreThreshold();
                })
                .toList();
        if (!perDatasetLimit) {
            return filtered.stream()
                    .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                    .limit(limit)
                    .toList();
        }
        List<KbHit> out = new ArrayList<>();
        for (Map.Entry<UUID, KbDataset> entry : datasets.entrySet()) {
            UUID id = entry.getKey();
            filtered.stream()
                    .filter(hit -> id.equals(hit.chunk().datasetId()))
                    .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                    .limit(Math.max(1, Math.min(entry.getValue().topK(), MAX_HITS)))
                    .forEach(out::add);
        }
        return out.stream()
                .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                .limit(MAX_HITS)
                .toList();
    }

    private List<KbHit> hybrid(TenantId tenant, List<UUID> datasetIds, String query, int limit) {
        float[] vector = embedder.embed(tenant, query);
        Map<UUID, KbChunk> chunks = new LinkedHashMap<>();
        Map<UUID, Double> scores = new LinkedHashMap<>();
        for (KbHit hit : store.searchVector(tenant, datasetIds, vector, limit)) {
            chunks.put(hit.chunk().id(), hit.chunk());
            scores.merge(hit.chunk().id(), VECTOR_WEIGHT * hit.score(), Double::sum);
        }
        for (KbHit hit : store.searchText(tenant, datasetIds, query, limit)) {
            chunks.putIfAbsent(hit.chunk().id(), hit.chunk());
            scores.merge(hit.chunk().id(), TEXT_WEIGHT * (hit.score() / (1 + hit.score())), Double::sum);
        }
        return scores.entrySet().stream()
                .map(entry -> new KbHit(chunks.get(entry.getKey()), entry.getValue()))
                .sorted((left, right) -> Double.compare(right.score(), left.score()))
                .limit(limit)
                .toList();
    }

    private static void requireRead(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.USE_KB_SEARCH, caller.tenant());
    }

    private static void requireManage(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_KB, caller.tenant());
    }

    // ---------------------------------------------------------------- DTOs

    public record DatasetBody(String name, String description, Integer topK, Double scoreThreshold) {}

    public record DocumentView(
            UUID id,
            UUID datasetId,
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
                    document.datasetId(),
                    document.title(),
                    document.sourceType().name(),
                    document.sourceRef(),
                    document.chunkCount(),
                    document.createdBy(),
                    document.createdAt(),
                    document.updatedAt());
        }
    }

    public record DatasetView(
            UUID id,
            String name,
            String description,
            int topK,
            double scoreThreshold,
            String status,
            String createdBy,
            Instant createdAt,
            Instant updatedAt) {
        static DatasetView of(KbDataset dataset) {
            return new DatasetView(
                    dataset.id(),
                    dataset.name(),
                    dataset.description(),
                    dataset.topK(),
                    dataset.scoreThreshold(),
                    dataset.status().name(),
                    dataset.createdBy(),
                    dataset.createdAt(),
                    dataset.updatedAt());
        }
    }

    public record ChunkView(UUID id, int ordinal, String heading, String content, int tokenCount) {
        static ChunkView of(KbChunk chunk) {
            return new ChunkView(chunk.id(), chunk.ordinal(), chunk.heading(), chunk.content(), chunk.tokenCount());
        }
    }

    public record HitView(
            int rank,
            UUID documentId,
            UUID datasetId,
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
                    chunk.datasetId(),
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
