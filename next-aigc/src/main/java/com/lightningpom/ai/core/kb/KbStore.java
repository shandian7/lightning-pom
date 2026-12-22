package com.lightningpom.ai.core.kb;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The knowledge base's storage port. Vector search is a dialect capability: PostgreSQL uses pgvector + HNSW, while
 * MySQL and SQLite load the tenant's chunks and rank in the adapter. The contract is the same either way.
 */
public interface KbStore {

    PageResult<KbDocument> pageDocuments(TenantId tenant, UUID datasetId, PageRequest request);

    void createDocument(KbDocument document, List<KbChunk> chunks);

    boolean deleteDocument(TenantId tenant, UUID id);

    List<KbDataset> listDatasets(TenantId tenant, KbDatasetStatus status);

    Optional<KbDataset> findDataset(TenantId tenant, UUID id);

    void createDataset(KbDataset dataset);

    /** Dialect-level insert-if-absent; returns whether a row was actually inserted. */
    boolean createDatasetIfAbsent(KbDataset dataset);

    boolean updateDataset(KbDataset dataset);

    boolean archiveDataset(TenantId tenant, UUID id, Instant updatedAt);

    List<KbChunk> listChunks(TenantId tenant, UUID documentId);

    List<KbHit> searchVector(TenantId tenant, List<UUID> datasetIds, float[] query, int limit);

    List<KbHit> searchText(TenantId tenant, List<UUID> datasetIds, String query, int limit);
}
