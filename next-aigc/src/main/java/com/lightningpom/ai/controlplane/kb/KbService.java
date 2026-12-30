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

import com.lightningpom.ai.core.kb.KbChunk;
import com.lightningpom.ai.core.kb.KbDocument;
import com.lightningpom.ai.core.kb.KbEmbedder;
import com.lightningpom.ai.core.kb.KbEmbedding;
import com.lightningpom.ai.core.kb.KbHit;
import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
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

    static final double VECTOR_WEIGHT = 0.65;
    static final double TEXT_WEIGHT = 0.35;
    static final int MAX_CONTENT_CHARS = 1_048_576;
    static final int MAX_HITS = 50;

    private final KbStore store;
    private final AuditRecorder audit;
    private final Clock clock;
    private final KbSearchSupport searchSupport;
    private final KbIngestSupport ingestSupport;

    public KbService(KbStore store, KbEmbedder embedder, AuditRecorder audit, Clock clock) {
        this.store = store;
        // The store's column is fixed at KbEmbedding.DIMENSIONS on every dialect. An embedder that cannot
        // produce that width would write vectors the ranker cannot compare, so the mismatch is refused when
        // the service is built rather than on the first ingest.
        if (embedder.dimensions() != KbEmbedding.DIMENSIONS) {
            throw new IllegalArgumentException(
                    "the knowledge-base embedder must produce " + KbEmbedding.DIMENSIONS + " dimensions");
        }
        this.audit = audit;
        this.clock = clock;
        this.searchSupport = new KbSearchSupport(store, embedder, audit, clock, this);
        this.ingestSupport = new KbIngestSupport(store, embedder, audit, clock, this);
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
        return ingestSupport.ingest(caller, datasetId, title, sourceType, sourceRef, content);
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

    KbDataset ensureDefaultDataset(Principal caller) {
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

    KbDataset requireDataset(Principal caller, UUID id) {
        return store.findDataset(caller.tenant(), id)
                .filter(dataset -> dataset.status() == KbDatasetStatus.ACTIVE)
                .orElseThrow(() -> new IllegalArgumentException("the dataset does not exist or is archived"));
    }

    private static void validateDataset(DatasetBody body) {
        requireValidName(body);
        requireValidDescription(body);
        int topK = defaultTopK(body.topK());
        double threshold = defaultThreshold(body.scoreThreshold());
        if (topK < 1 || topK > 50) {
            throw new IllegalArgumentException("topK must be between 1 and 50");
        }
        if (threshold < 0 || threshold > 1) {
            throw new IllegalArgumentException("scoreThreshold must be between 0 and 1");
        }
    }

    private static void requireValidName(DatasetBody body) {
        if (body == null
                || body.name() == null
                || body.name().isBlank()
                || body.name().length() > 200) {
            throw new IllegalArgumentException("a dataset name is required and at most 200 characters");
        }
    }

    private static void requireValidDescription(DatasetBody body) {
        if (body.description() != null && body.description().length() > 500) {
            throw new IllegalArgumentException("a dataset description is at most 500 characters");
        }
    }

    private static int defaultTopK(Integer topK) {
        return topK == null ? 5 : topK;
    }

    private static double defaultThreshold(Double scoreThreshold) {
        return scoreThreshold == null ? 0.30 : scoreThreshold;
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
        return searchSupport.retrieve(caller, query, mode, topK, datasetIds, source);
    }

    static void requireRead(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.USE_KB_SEARCH, caller.tenant());
    }

    static void requireManage(Principal caller) {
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
