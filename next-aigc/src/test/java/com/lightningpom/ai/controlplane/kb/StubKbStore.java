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
import com.lightningpom.ai.core.kb.KbHit;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** A read-only knowledge-base store whose search results and failure are scripted by the test. */
final class StubKbStore implements KbStore {

    private final Map<UUID, KbDataset> datasets = new LinkedHashMap<>();
    private List<KbHit> hits = List.of();
    private RuntimeException failure;

    void dataset(KbDataset dataset) {
        datasets.put(dataset.id(), dataset);
    }

    void hits(List<KbHit> value) {
        hits = value;
    }

    void failure(RuntimeException value) {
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
