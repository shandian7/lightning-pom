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
package com.lightningpom.ai.infra.jdbc.kb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.core.kb.KbChunk;
import com.lightningpom.ai.core.kb.KbDocument;
import com.lightningpom.ai.core.kb.KbEmbedding;
import com.lightningpom.ai.core.kb.KbHashingEmbedder;
import com.lightningpom.ai.core.kb.KbHit;
import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The MySQL/SQLite path of {@link JdbcKbStore}: JSON vectors and the in-adapter ranker. */
class JdbcKbStoreTest {

    private static final UUID DEFAULT_DATASET_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final Instant AT = Instant.parse("2026-12-05T09:00:00Z");
    private static final KbHashingEmbedder EMBEDDER = new KbHashingEmbedder();

    @Test
    void documentChunksRoundTripAndTheFallbackRanksThem(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("kb.db"))) {
            KbStore store = store(fixture);
            store.createDataset(new KbDataset(
                    TenantId.STANDALONE,
                    DEFAULT_DATASET_ID,
                    "Default",
                    null,
                    5,
                    0.0,
                    KbDatasetStatus.ACTIVE,
                    "test",
                    AT,
                    AT));
            KbDocument document = document(TenantId.STANDALONE, "Backup runbook");
            store.createDocument(
                    document,
                    List.of(
                            chunk(document, 0, "Backup", "backup disk full permissions restore"),
                            chunk(document, 1, "Network", "network firewall routing")));

            assertEquals(
                    1,
                    store.pageDocuments(TenantId.STANDALONE, null, PageRequest.of(1, 20))
                            .records()
                            .size());
            List<KbHit> vector = store.searchVector(
                    TenantId.STANDALONE, List.of(), EMBEDDER.embed(TenantId.STANDALONE, "disk backup"), 5);
            assertFalse(vector.isEmpty());
            assertTrue(vector.getFirst().chunk().content().contains("disk"));
            assertTrue(vector.getFirst().score() > 0);

            List<KbHit> text = store.searchText(TenantId.STANDALONE, List.of(), "firewall", 5);
            assertEquals(1, text.size());
            assertTrue(text.getFirst().chunk().content().contains("firewall"));

            assertTrue(store.deleteDocument(TenantId.STANDALONE, document.id()));
            assertTrue(store.pageDocuments(TenantId.STANDALONE, null, PageRequest.of(1, 20))
                    .records()
                    .isEmpty());
            assertTrue(
                    store.searchVector(TenantId.STANDALONE, List.of(), EMBEDDER.embed(TenantId.STANDALONE, "disk"), 5)
                            .isEmpty());
        }
    }

    @Test
    void datasetLifecycleIsTenantScopedAndArchiveLeavesTheDefaultSearch(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("kb.db"))) {
            KbStore store = store(fixture);
            UUID activeId = UUID.randomUUID();
            UUID archivedId = UUID.randomUUID();
            assertTrue(store.createDatasetIfAbsent(
                    dataset(TenantId.STANDALONE, activeId, "Active", KbDatasetStatus.ACTIVE)));
            assertTrue(store.createDatasetIfAbsent(
                    dataset(TenantId.STANDALONE, archivedId, "Archived", KbDatasetStatus.ACTIVE)));
            store.createDatasetIfAbsent(
                    dataset(TenantId.STANDALONE, UUID.randomUUID(), "Spare", KbDatasetStatus.ACTIVE));

            assertEquals(3, store.listDatasets(TenantId.STANDALONE, null).size());
            assertEquals(
                    3,
                    store.listDatasets(TenantId.STANDALONE, KbDatasetStatus.ACTIVE)
                            .size());
            assertEquals(
                    0,
                    store.listDatasets(TenantId.STANDALONE, KbDatasetStatus.ARCHIVED)
                            .size());
            assertTrue(store.findDataset(TenantId.STANDALONE, activeId).isPresent());
            assertTrue(store.findDataset(TenantId.STANDALONE, UUID.randomUUID()).isEmpty());
            assertTrue(store.listDatasets(new TenantId(UUID.randomUUID()), null).isEmpty());

            assertTrue(store.updateDataset(dataset(TenantId.STANDALONE, activeId, "Renamed", KbDatasetStatus.ACTIVE)));
            assertFalse(store.updateDataset(
                    dataset(new TenantId(UUID.randomUUID()), UUID.randomUUID(), "Ghost", KbDatasetStatus.ACTIVE)));
            assertEquals(
                    "Renamed",
                    store.findDataset(TenantId.STANDALONE, activeId)
                            .orElseThrow()
                            .name());

            // the idempotent insert must not overwrite the stored row
            assertFalse(store.createDatasetIfAbsent(
                    dataset(TenantId.STANDALONE, activeId, "Sneaky", KbDatasetStatus.ACTIVE)));
            assertEquals(
                    "Renamed",
                    store.findDataset(TenantId.STANDALONE, activeId)
                            .orElseThrow()
                            .name());

            assertTrue(store.archiveDataset(TenantId.STANDALONE, archivedId, AT));
            assertFalse(store.archiveDataset(TenantId.STANDALONE, archivedId, AT));
            assertEquals(
                    1,
                    store.listDatasets(TenantId.STANDALONE, KbDatasetStatus.ARCHIVED)
                            .size());
            assertEquals(
                    2,
                    store.listDatasets(TenantId.STANDALONE, KbDatasetStatus.ACTIVE)
                            .size());

            KbDocument live = documentIn(activeId, "Live runbook");
            KbDocument archived = documentIn(archivedId, "Archived runbook");
            store.createDocument(live, List.of(chunk(live, 0, "Live", "live firewall notes")));
            store.createDocument(archived, List.of(chunk(archived, 0, "Archived", "archived firewall notes")));

            // an archived dataset drops out of the unfiltered search
            List<KbHit> text = store.searchText(TenantId.STANDALONE, List.of(), "firewall", 5);
            assertEquals(1, text.size());
            assertEquals(live.id(), text.getFirst().chunk().documentId());
            List<KbHit> vector = store.searchVector(
                    TenantId.STANDALONE, List.of(), EMBEDDER.embed(TenantId.STANDALONE, "firewall"), 5);
            assertEquals(1, vector.size());
            assertEquals(live.id(), vector.getFirst().chunk().documentId());
        }
    }

    @Test
    void chunksComeBackInOrdinalOrderAndDocumentsFilterByDataset(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("kb.db"))) {
            KbStore store = store(fixture);
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            store.createDatasetIfAbsent(dataset(TenantId.STANDALONE, first, "First", KbDatasetStatus.ACTIVE));
            store.createDatasetIfAbsent(dataset(TenantId.STANDALONE, second, "Second", KbDatasetStatus.ACTIVE));

            KbDocument left = documentIn(first, "Left");
            KbDocument right = documentIn(second, "Right");
            store.createDocument(
                    left,
                    List.of(
                            chunk(left, 2, "Third", "ordered alpha"),
                            chunk(left, 0, "First", "ordered alpha"),
                            chunk(left, 1, "Second", "ordered alpha")));
            store.createDocument(right, List.of(chunk(right, 0, "Right", "ordered beta")));

            assertEquals(
                    List.of(0, 1, 2),
                    store.listChunks(TenantId.STANDALONE, left.id()).stream()
                            .map(KbChunk::ordinal)
                            .toList());
            assertEquals(
                    1,
                    store.pageDocuments(TenantId.STANDALONE, first, PageRequest.of(1, 20))
                            .records()
                            .size());
            assertEquals(
                    right.id(),
                    store.pageDocuments(TenantId.STANDALONE, second, PageRequest.of(1, 20))
                            .records()
                            .getFirst()
                            .id());

            // naming the datasets explicitly widens the candidate set instead of reading the active list
            assertEquals(
                    3,
                    store.searchText(TenantId.STANDALONE, List.of(first), "ordered", 5)
                            .size());
            assertEquals(
                    4,
                    store.searchText(TenantId.STANDALONE, List.of(first, second), "ordered", 5)
                            .size());
        }
    }

    @Test
    void postgresDatasetInsertRunsOnTheSameSchema(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("kb.db"))) {
            // the PostgreSQL upsert is plain SQL besides ON CONFLICT, so it must survive the shared schema
            KbStore store = new JdbcKbStore(
                    fixture.jdbc(),
                    new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())),
                    DatabaseVendor.POSTGRESQL);
            UUID id = UUID.randomUUID();
            assertTrue(store.createDatasetIfAbsent(dataset(TenantId.STANDALONE, id, "Pg", KbDatasetStatus.ACTIVE)));
            assertFalse(store.createDatasetIfAbsent(dataset(TenantId.STANDALONE, id, "Again", KbDatasetStatus.ACTIVE)));
            assertEquals(
                    "Pg",
                    store.findDataset(TenantId.STANDALONE, id).orElseThrow().name());
        }
    }

    @Test
    void anotherTenantCannotReadTheChunks(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("kb.db"))) {
            KbStore store = store(fixture);
            KbDocument document = document(TenantId.STANDALONE, "SOP");
            store.createDocument(document, List.of(chunk(document, 0, "SOP", "only this tenant can read it")));

            TenantId other = new TenantId(UUID.randomUUID());
            assertTrue(store.searchText(other, List.of(), "tenant", 5).isEmpty());
            assertTrue(store.searchVector(other, List.of(), EMBEDDER.embed(other, "tenant"), 5)
                    .isEmpty());
            assertFalse(store.deleteDocument(other, document.id()));
        }
    }

    private static KbStore store(SqliteFixture fixture) {
        return new JdbcKbStore(
                fixture.jdbc(),
                new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())),
                DatabaseVendor.SQLITE);
    }

    private static KbDataset dataset(TenantId tenant, UUID id, String name, KbDatasetStatus status) {
        return new KbDataset(tenant, id, name, null, 5, 0.0, status, "test", AT, AT);
    }

    private static KbDocument documentIn(UUID datasetId, String title) {
        return new KbDocument(
                TenantId.STANDALONE,
                UUID.randomUUID(),
                datasetId,
                title,
                KbSourceType.SOP,
                "runbook",
                1,
                "owner",
                AT,
                AT);
    }

    private static KbDocument document(TenantId tenant, String title) {
        return new KbDocument(
                tenant, UUID.randomUUID(), DEFAULT_DATASET_ID, title, KbSourceType.SOP, "runbook", 2, "owner", AT, AT);
    }

    private static KbChunk chunk(KbDocument document, int ordinal, String heading, String content) {
        return new KbChunk(
                document.tenant(),
                UUID.randomUUID(),
                document.datasetId(),
                document.id(),
                document.title(),
                document.sourceType(),
                ordinal,
                heading,
                content,
                EMBEDDER.embed(document.tenant(), content),
                KbEmbedding.tokens(content).size(),
                AT);
    }
}
