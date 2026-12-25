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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.ai.core.kb.KbChunk;
import com.lightningpom.ai.core.kb.KbDocument;
import com.lightningpom.ai.core.kb.KbHit;
import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The PostgreSQL and MySQL plans have to be right even on a machine that only has SQLite: the dialect tests that
 * prove them end to end are opt-in, so these drive the same branch selection through a stubbed {@link JdbcTemplate}
 * and inspect the SQL that would have been sent.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
class JdbcKbStoreDialectTest {

    private static final Instant AT = Instant.parse("2026-11-25T00:00:00Z");

    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        transactions = mock(TransactionTemplate.class);
        doAnswer(invocation -> {
                    ((Consumer<TransactionStatus>) invocation.getArgument(0)).accept(null);
                    return null;
                })
                .when(transactions)
                .executeWithoutResult(any());
        doReturn(List.of()).when(jdbc).query(anyString(), any(RowMapper.class), any(Object[].class));
    }

    @Test
    void thePostgresVectorAndTextPlansReachTheTemplate() {
        KbStore store = new JdbcKbStore(jdbc, transactions, DatabaseVendor.POSTGRESQL);
        UUID datasetId = UUID.randomUUID();

        // both the named-dataset and active-only predicates have to be exercised
        store.searchVector(TenantId.STANDALONE, List.of(datasetId), new float[] {1f, 0f}, 5);
        store.searchVector(TenantId.STANDALONE, List.of(), new float[] {1f, 0f}, 5);
        store.searchText(TenantId.STANDALONE, List.of(datasetId), "firewall", 5);
        store.searchText(TenantId.STANDALONE, List.of(), "firewall", 5);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).query(sql.capture(), any(RowMapper.class), any(Object[].class));
        List<String> statements = sql.getAllValues();
        assertTrue(
                statements.stream().anyMatch(text -> text.contains("<=>")),
                "the cosine operator has to come from the vector plan");
        assertTrue(
                statements.stream().anyMatch(text -> text.contains("ts_rank_cd")),
                "the ranked term has to come from the text plan");
        assertTrue(
                statements.stream().filter(text -> text.contains("kb_chunk")).count() >= 2,
                "both the vector and the text plan query kb_chunk");
    }

    @Test
    void thePostgresDocumentWriteUsesTheVectorInsert() {
        KbStore store = new JdbcKbStore(jdbc, transactions, DatabaseVendor.POSTGRESQL);
        KbChunk chunk = new KbChunk(
                TenantId.STANDALONE,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "title",
                KbSourceType.SOP,
                0,
                "heading",
                "content",
                new float[] {1f},
                1,
                AT);
        store.createDocument(documentOf(chunk), List.of(chunk));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).batchUpdate(sql.capture(), any(List.class));
        assertTrue(
                sql.getValue().contains("?::vector"),
                "the PostgreSQL chunk write has to bind the embedding as a vector literal");
    }

    @Test
    void thePostgresTextPlanCanShortCircuitOnItsOwnHits() {
        KbStore store = new JdbcKbStore(jdbc, transactions, DatabaseVendor.POSTGRESQL);
        doReturn(List.of(mock(KbHit.class))).when(jdbc).query(anyString(), any(RowMapper.class), any(Object[].class));
        assertEquals(
                1,
                store.searchText(TenantId.STANDALONE, List.of(UUID.randomUUID()), "firewall", 5)
                        .size(),
                "a non-empty ranked result must not fall through to the in-app ranker");
    }

    @Test
    void severalNamedDatasetsAreJoinedIntoOneInPredicate() {
        KbStore store = new JdbcKbStore(jdbc, transactions, DatabaseVendor.POSTGRESQL);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        store.searchVector(TenantId.STANDALONE, List.of(first, second), new float[] {1f}, 5);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, atLeastOnce()).query(sql.capture(), any(RowMapper.class), any(Object[].class));
        assertTrue(
                sql.getAllValues().stream().anyMatch(text -> text.contains("(?,?)")),
                "two named datasets must become two placeholders in one IN list");
    }

    @Test
    void aChunkWithoutADatasetIsWrittenWithANullDatasetColumn() {
        KbStore store = new JdbcKbStore(jdbc, transactions, DatabaseVendor.SQLITE);
        UUID documentId = UUID.randomUUID();
        KbDocument document = new KbDocument(
                TenantId.STANDALONE, documentId, null, "doc", KbSourceType.SOP, "runbook", 1, "owner", AT, AT);
        KbChunk chunk = new KbChunk(
                TenantId.STANDALONE,
                UUID.randomUUID(),
                null,
                documentId,
                "title",
                KbSourceType.SOP,
                0,
                "heading",
                "content",
                new float[] {1f},
                1,
                AT);
        store.createDocument(document, List.of(chunk));
        ArgumentCaptor<List<Object[]>> batch = ArgumentCaptor.forClass(List.class);
        verify(jdbc).batchUpdate(anyString(), batch.capture());
        assertNull(batch.getValue().getFirst()[2], "an absent dataset stays SQL NULL");
    }

    @Test
    void theHitMapperReadsTheScoreAndKeepsAnAbsentDatasetNull() throws Exception {
        UUID documentId = UUID.randomUUID();
        ResultSet row = mock(ResultSet.class);
        when(row.getString("tenant_id")).thenReturn(TenantId.STANDALONE.toString());
        when(row.getString("id")).thenReturn(UUID.randomUUID().toString());
        when(row.getString("dataset_id")).thenReturn(null);
        when(row.getString("document_id")).thenReturn(documentId.toString());
        when(row.getString("title")).thenReturn("t");
        when(row.getString("source_type")).thenReturn("SOP");
        when(row.getInt("ordinal")).thenReturn(0);
        when(row.getString("heading")).thenReturn("h");
        when(row.getString("content")).thenReturn("c");
        when(row.getString("embedding")).thenReturn("[1,0]");
        when(row.getInt("token_count")).thenReturn(2);
        when(row.getLong("created_at_epoch_millis")).thenReturn(AT.toEpochMilli());
        when(row.getDouble("score")).thenReturn(0.5);
        doAnswer(invocation -> {
                    RowMapper<KbHit> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(row, 0));
                })
                .when(jdbc)
                .query(anyString(), any(RowMapper.class), any(Object[].class));

        KbStore store = new JdbcKbStore(jdbc, transactions, DatabaseVendor.POSTGRESQL);
        List<KbHit> hits = store.searchText(TenantId.STANDALONE, List.of(), "firewall", 5);
        assertEquals(1, hits.size());
        assertEquals(0.5, hits.getFirst().score());
    }

    @Test
    void postgresUsesTheOnConflictUpsert() {
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        new JdbcKbStore(jdbc, transactions, DatabaseVendor.POSTGRESQL).createDatasetIfAbsent(dataset("OnConflict"));
        verify(jdbc).update(sql.capture(), any(Object[].class));
        assertTrue(sql.getValue().contains("ON CONFLICT (tenant_id, id) DO NOTHING"));
    }

    @Test
    void mysqlUsesTheInsertIgnoreUpsert() {
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        new JdbcKbStore(jdbc, transactions, DatabaseVendor.MYSQL).createDatasetIfAbsent(dataset("InsertIgnore"));
        verify(jdbc).update(sql.capture(), any(Object[].class));
        assertTrue(sql.getValue().startsWith("INSERT IGNORE INTO kb_dataset"));
    }

    private static KbDocument documentOf(KbChunk chunk) {
        return new KbDocument(
                chunk.tenant(),
                chunk.documentId(),
                chunk.datasetId(),
                "doc",
                KbSourceType.SOP,
                "runbook",
                1,
                "owner",
                AT,
                AT);
    }

    private static KbDataset dataset(String name) {
        return new KbDataset(
                TenantId.STANDALONE, UUID.randomUUID(), name, null, 5, 0.0, KbDatasetStatus.ACTIVE, "test", AT, AT);
    }
}
