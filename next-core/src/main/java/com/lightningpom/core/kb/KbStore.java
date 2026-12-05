package com.lightningpom.core.kb;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.util.List;
import java.util.UUID;

/**
 * The knowledge base's storage port. Vector search is a dialect capability: PostgreSQL uses pgvector + HNSW, while
 * MySQL and SQLite load the tenant's chunks and rank in the adapter. The contract is the same either way.
 */
public interface KbStore {

    PageResult<KbDocument> pageDocuments(TenantId tenant, PageRequest request);

    void createDocument(KbDocument document, List<KbChunk> chunks);

    boolean deleteDocument(TenantId tenant, UUID id);

    List<KbHit> searchVector(TenantId tenant, float[] query, int limit);

    List<KbHit> searchText(TenantId tenant, String query, int limit);
}
