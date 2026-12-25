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

import com.lightningpom.ai.controlplane.kb.KbService.HitView;
import com.lightningpom.ai.controlplane.kb.KbService.Mode;
import com.lightningpom.ai.controlplane.kb.KbService.SearchView;
import com.lightningpom.ai.core.kb.KbChunk;
import com.lightningpom.ai.core.kb.KbEmbedder;
import com.lightningpom.ai.core.kb.KbHit;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.security.Principal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Search retrieval, hybrid scoring and dataset resolution for {@link KbService}. */
final class KbSearchSupport {

    private final KbStore store;
    private final KbEmbedder embedder;
    private final AuditRecorder audit;
    private final Clock clock;
    private final KbService host;

    KbSearchSupport(KbStore store, KbEmbedder embedder, AuditRecorder audit, Clock clock, KbService host) {
        this.store = store;
        this.embedder = embedder;
        this.audit = audit;
        this.clock = clock;
        this.host = host;
    }

    SearchView retrieve(Principal caller, String query, Mode mode, Integer topK, List<UUID> datasetIds, String source) {
        KbService.requireRead(caller);
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("a search query is required");
        }
        long started = System.nanoTime();
        List<UUID> resolved = resolveDatasetIds(caller, datasetIds);
        Map<UUID, KbDataset> datasets = new LinkedHashMap<>();
        for (UUID id : resolved) {
            datasets.put(id, host.requireDataset(caller, id));
        }
        int limit = topK == null ? KbService.MAX_HITS : Math.min(Math.max(topK, 1), KbService.MAX_HITS);
        List<KbHit> hits =
                retrieveHits(caller, query, mode == null ? Mode.HYBRID : mode, resolved, datasets, limit, topK == null);
        long tookMillis = (System.nanoTime() - started) / 1_000_000;
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                KbService.QUERY_ACTION,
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

    List<UUID> resolveDatasetIds(Principal caller, List<UUID> datasetIds) {
        if (datasetIds == null || datasetIds.isEmpty()) {
            return store.listDatasets(caller.tenant(), KbDatasetStatus.ACTIVE).stream()
                    .map(KbDataset::id)
                    .toList();
        }
        return new ArrayList<>(new LinkedHashSet<>(datasetIds));
    }

    List<KbHit> retrieveHits(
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
                    .limit(Math.max(1, Math.min(entry.getValue().topK(), KbService.MAX_HITS)))
                    .forEach(out::add);
        }
        return out.stream()
                .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                .limit(KbService.MAX_HITS)
                .toList();
    }

    List<KbHit> hybrid(TenantId tenant, List<UUID> datasetIds, String query, int limit) {
        float[] vector = embedder.embed(tenant, query);
        Map<UUID, KbChunk> chunks = new LinkedHashMap<>();
        Map<UUID, Double> scores = new LinkedHashMap<>();
        for (KbHit hit : store.searchVector(tenant, datasetIds, vector, limit)) {
            chunks.put(hit.chunk().id(), hit.chunk());
            scores.merge(hit.chunk().id(), KbService.VECTOR_WEIGHT * hit.score(), Double::sum);
        }
        for (KbHit hit : store.searchText(tenant, datasetIds, query, limit)) {
            chunks.putIfAbsent(hit.chunk().id(), hit.chunk());
            scores.merge(hit.chunk().id(), KbService.TEXT_WEIGHT * (hit.score() / (1 + hit.score())), Double::sum);
        }
        return scores.entrySet().stream()
                .map(entry -> new KbHit(chunks.get(entry.getKey()), entry.getValue()))
                .sorted((left, right) -> Double.compare(right.score(), left.score()))
                .limit(limit)
                .toList();
    }
}
