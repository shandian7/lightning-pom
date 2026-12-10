package com.lightningpom.infra.jdbc.kb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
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
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.SqliteFixture;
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
