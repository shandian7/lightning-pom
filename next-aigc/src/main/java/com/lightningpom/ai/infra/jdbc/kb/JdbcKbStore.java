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

import com.lightningpom.ai.core.kb.KbChunk;
import com.lightningpom.ai.core.kb.KbDocument;
import com.lightningpom.ai.core.kb.KbEmbedding;
import com.lightningpom.ai.core.kb.KbHit;
import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The knowledge base rows. PostgreSQL reads the {@code vector(256)} column through pgvector's cosine operator and
 * lets HNSW order the candidates; MySQL and SQLite store a JSON array and this adapter ranks in the application.
 * Both paths return the same {@link KbHit} shape, so the mode comparison in the test bench is honest about score
 * and latency without branching in the API. Datasets are tenant rows; every search excludes archived datasets.
 */
public class JdbcKbStore implements KbStore {

    private static final String DOCUMENT_COLUMNS =
            "tenant_id, id, dataset_id, title, source_type, source_ref, chunk_count, created_by,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";

    private static final String CHUNK_COLUMNS =
            "c.tenant_id, c.id, c.dataset_id, c.document_id, d.title, d.source_type, c.ordinal, c.heading, c.content,"
                    + " c.embedding, c.token_count, c.created_at_epoch_millis";

    private static final String CHUNK_JOIN =
            " FROM kb_chunk c JOIN kb_document d ON d.tenant_id = c.tenant_id AND d.id = c.document_id";
    private static final String INSERT_DOCUMENT =
            "INSERT INTO kb_document (" + DOCUMENT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String INSERT_CHUNK =
            "INSERT INTO kb_chunk (tenant_id, id, dataset_id, document_id, ordinal, heading, content, embedding,"
                    + " token_count, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String INSERT_CHUNK_VECTOR =
            "INSERT INTO kb_chunk (tenant_id, id, dataset_id, document_id, ordinal, heading, content, embedding,"
                    + " token_count, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?::vector, ?, ?)";

    private static final String DELETE_CHUNKS = "DELETE FROM kb_chunk WHERE tenant_id = ? AND document_id = ?";

    private static final String DELETE_DOCUMENT = "DELETE FROM kb_document WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_ALL_CHUNKS = "SELECT " + CHUNK_COLUMNS + CHUNK_JOIN + " WHERE c.tenant_id = ?";
    private static final String LIST_CHUNKS =
            "SELECT " + CHUNK_COLUMNS + CHUNK_JOIN + " WHERE c.tenant_id = ? AND c.document_id = ? ORDER BY c.ordinal";

    private static final String SEARCH_VECTOR_HEAD = "SELECT " + CHUNK_COLUMNS
            + ", 1 - (c.embedding <=> ?::vector) AS score" + CHUNK_JOIN + " WHERE c.tenant_id = ?";
    private static final String SEARCH_VECTOR_TAIL = " ORDER BY c.embedding <=> ?::vector LIMIT ?";

    private static final String SEARCH_TEXT_HEAD = "SELECT " + CHUNK_COLUMNS
            + ", ts_rank_cd(to_tsvector('simple', c.content), plainto_tsquery('simple', ?)) AS score"
            + CHUNK_JOIN + " WHERE c.tenant_id = ? AND to_tsvector('simple', c.content)"
            + " @@ plainto_tsquery('simple', ?)";
    private static final String SEARCH_TEXT_TAIL = " ORDER BY score DESC LIMIT ?";

    private static final String DATASET_COLUMNS =
            "tenant_id, id, name, description, top_k, score_threshold, status, created_by,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";
    private static final String SELECT_DATASETS = "SELECT " + DATASET_COLUMNS + " FROM kb_dataset WHERE tenant_id = ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final DatabaseVendor vendor;

    public JdbcKbStore(JdbcTemplate jdbc, TransactionTemplate transactions, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.vendor = vendor;
    }

    @Override
    public PageResult<KbDocument> pageDocuments(TenantId tenant, UUID datasetId, PageRequest request) {
        String predicate = datasetId == null ? "" : " AND dataset_id = ?";
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        if (datasetId != null) {
            args.add(datasetId.toString());
        }
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*) FROM kb_document WHERE tenant_id = ?" + predicate,
                "SELECT " + DOCUMENT_COLUMNS + " FROM kb_document WHERE tenant_id = ?" + predicate
                        + " ORDER BY created_at_epoch_millis DESC LIMIT ? OFFSET ?",
                DOCUMENT_MAPPER,
                request,
                args);
    }

    @Override
    public void createDocument(KbDocument document, List<KbChunk> chunks) {
        transactions.executeWithoutResult(status -> {
            jdbc.update(
                    INSERT_DOCUMENT,
                    document.tenant().toString(),
                    document.id().toString(),
                    uuidString(document.datasetId()),
                    document.title(),
                    document.sourceType().name(),
                    document.sourceRef(),
                    document.chunkCount(),
                    document.createdBy(),
                    document.createdAt().toEpochMilli(),
                    document.updatedAt().toEpochMilli());
            List<Object[]> batch = new ArrayList<>();
            for (KbChunk chunk : chunks) {
                batch.add(new Object[] {
                    chunk.tenant().toString(),
                    chunk.id().toString(),
                    uuidString(chunk.datasetId()),
                    chunk.documentId().toString(),
                    chunk.ordinal(),
                    chunk.heading(),
                    chunk.content(),
                    vectorLiteral(chunk.embedding()),
                    chunk.tokenCount(),
                    chunk.createdAt().toEpochMilli()
                });
            }
            jdbc.batchUpdate(vendor == DatabaseVendor.POSTGRESQL ? INSERT_CHUNK_VECTOR : INSERT_CHUNK, batch);
        });
    }

    @Override
    public boolean deleteDocument(TenantId tenant, UUID id) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            jdbc.update(DELETE_CHUNKS, tenant.toString(), id.toString());
            return jdbc.update(DELETE_DOCUMENT, tenant.toString(), id.toString()) > 0;
        }));
    }

    @Override
    public List<KbDataset> listDatasets(TenantId tenant, KbDatasetStatus status) {
        String sql =
                SELECT_DATASETS + (status == null ? "" : " AND status = ?") + " ORDER BY updated_at_epoch_millis DESC";
        return status == null
                ? jdbc.query(sql, DATASET_MAPPER, tenant.toString())
                : jdbc.query(sql, DATASET_MAPPER, tenant.toString(), status.name());
    }

    @Override
    public Optional<KbDataset> findDataset(TenantId tenant, UUID id) {
        return jdbc.query(FIND_DATASET, DATASET_MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public void createDataset(KbDataset dataset) {
        jdbc.update(INSERT_DATASET, datasetArgs(dataset));
    }

    @Override
    public boolean createDatasetIfAbsent(KbDataset dataset) {
        String prefix = switch (vendor) {
            case POSTGRESQL ->
                "INSERT INTO kb_dataset (" + DATASET_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                        + " ON CONFLICT (tenant_id, id) DO NOTHING";
            case MYSQL ->
                "INSERT IGNORE INTO kb_dataset (" + DATASET_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            case SQLITE ->
                "INSERT OR IGNORE INTO kb_dataset (" + DATASET_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        };
        return jdbc.update(prefix, datasetArgs(dataset)) > 0;
    }

    @Override
    public boolean updateDataset(KbDataset dataset) {
        return jdbc.update(
                        UPDATE_DATASET,
                        dataset.name(),
                        dataset.description(),
                        dataset.topK(),
                        dataset.scoreThreshold(),
                        dataset.updatedAt().toEpochMilli(),
                        dataset.tenant().toString(),
                        dataset.id().toString())
                > 0;
    }

    @Override
    public boolean archiveDataset(TenantId tenant, UUID id, Instant updatedAt) {
        return jdbc.update(ARCHIVE_DATASET, updatedAt.toEpochMilli(), tenant.toString(), id.toString()) > 0;
    }

    @Override
    public List<KbChunk> listChunks(TenantId tenant, UUID documentId) {
        return jdbc.query(LIST_CHUNKS, CHUNK_MAPPER, tenant.toString(), documentId.toString());
    }

    @Override
    public List<KbHit> searchVector(TenantId tenant, List<UUID> datasetIds, float[] query, int limit) {
        if (vendor == DatabaseVendor.POSTGRESQL) {
            String sql = SEARCH_VECTOR_HEAD + datasetPredicate(datasetIds) + SEARCH_VECTOR_TAIL;
            List<Object> args = new ArrayList<>();
            args.add(vectorLiteral(query));
            args.add(tenant.toString());
            args.addAll(datasetArguments(datasetIds));
            args.add(vectorLiteral(query));
            args.add(limit);
            return jdbc.query(sql, HIT_MAPPER, args.toArray());
        }
        return inAppVector(tenant, datasetIds, query, limit);
    }

    @Override
    public List<KbHit> searchText(TenantId tenant, List<UUID> datasetIds, String query, int limit) {
        if (vendor == DatabaseVendor.POSTGRESQL) {
            String sql = SEARCH_TEXT_HEAD + datasetPredicate(datasetIds) + SEARCH_TEXT_TAIL;
            List<Object> args = new ArrayList<>();
            args.add(query);
            args.add(tenant.toString());
            args.add(query);
            args.addAll(datasetArguments(datasetIds));
            args.add(limit);
            List<KbHit> hits = jdbc.query(sql, HIT_MAPPER, args.toArray());
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        return inAppText(tenant, datasetIds, query, limit);
    }

    private String datasetPredicate(List<UUID> datasetIds) {
        if (datasetIds == null || datasetIds.isEmpty()) {
            return " AND d.dataset_id IN (SELECT ds.id FROM kb_dataset ds"
                    + " WHERE ds.tenant_id = c.tenant_id AND ds.status = 'ACTIVE')";
        }
        StringBuilder out = new StringBuilder(" AND d.dataset_id IN (");
        for (int i = 0; i < datasetIds.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append('?');
        }
        return out.append(')').toString();
    }

    private static List<Object> datasetArguments(List<UUID> datasetIds) {
        if (datasetIds == null || datasetIds.isEmpty()) {
            return List.of();
        }
        return datasetIds.stream().map(UUID::toString).map(Object.class::cast).toList();
    }

    private Set<UUID> activeDatasets(TenantId tenant, List<UUID> datasetIds) {
        if (datasetIds != null && !datasetIds.isEmpty()) {
            return new HashSet<>(datasetIds);
        }
        return new HashSet<>(listDatasets(tenant, KbDatasetStatus.ACTIVE).stream()
                .map(KbDataset::id)
                .toList());
    }

    private List<KbHit> inAppVector(TenantId tenant, List<UUID> datasetIds, float[] query, int limit) {
        Set<UUID> allowed = activeDatasets(tenant, datasetIds);
        List<KbChunk> chunks = jdbc.query(SELECT_ALL_CHUNKS, CHUNK_MAPPER, tenant.toString()).stream()
                .filter(chunk -> allowed.contains(chunk.datasetId()))
                .toList();
        return KbEmbedding.rankTopK(query, chunks, limit);
    }

    private List<KbHit> inAppText(TenantId tenant, List<UUID> datasetIds, String query, int limit) {
        Set<UUID> allowed = activeDatasets(tenant, datasetIds);
        return jdbc.query(SELECT_ALL_CHUNKS, CHUNK_MAPPER, tenant.toString()).stream()
                .filter(chunk -> allowed.contains(chunk.datasetId()))
                .map(chunk -> new KbHit(chunk, KbEmbedding.lexical(query, chunk.content())))
                .filter(hit -> hit.score() > 0)
                .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                .limit(limit)
                .toList();
    }

    private static Object[] datasetArgs(KbDataset dataset) {
        return new Object[] {
            dataset.tenant().toString(),
            dataset.id().toString(),
            dataset.name(),
            dataset.description(),
            dataset.topK(),
            dataset.scoreThreshold(),
            dataset.status().name(),
            dataset.createdBy(),
            dataset.createdAt().toEpochMilli(),
            dataset.updatedAt().toEpochMilli()
        };
    }

    private static final String INSERT_DATASET =
            "INSERT INTO kb_dataset (" + DATASET_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String FIND_DATASET = SELECT_DATASETS + " AND id = ?";
    private static final String UPDATE_DATASET =
            "UPDATE kb_dataset SET name = ?, description = ?, top_k = ?, score_threshold = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'ACTIVE'";
    private static final String ARCHIVE_DATASET =
            "UPDATE kb_dataset SET status = 'ARCHIVED', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'ACTIVE'";

    private static String uuidString(UUID value) {
        return value == null ? null : value.toString();
    }

    private static UUID uuidOrNull(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        String value = rs.getString(column);
        return value == null || value.isBlank() ? null : UUID.fromString(value);
    }

    private static String vectorLiteral(float[] vector) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(vector[i]);
        }
        return out.append(']').toString();
    }

    private static float[] parseVector(String text) {
        String body = text.trim();
        if (body.startsWith("[")) {
            body = body.substring(1);
        }
        if (body.endsWith("]")) {
            body = body.substring(0, body.length() - 1);
        }
        String[] parts = body.split(",");
        float[] vector = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            vector[i] = Float.parseFloat(parts[i].trim());
        }
        return vector;
    }

    private static final RowMapper<KbDataset> DATASET_MAPPER = (rs, rowNum) -> new KbDataset(
            new TenantId(UUID.fromString(rs.getString("tenant_id"))),
            UUID.fromString(rs.getString("id")),
            rs.getString("name"),
            rs.getString("description"),
            rs.getInt("top_k"),
            rs.getDouble("score_threshold"),
            KbDatasetStatus.valueOf(rs.getString("status")),
            rs.getString("created_by"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
            Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));

    private static final RowMapper<KbDocument> DOCUMENT_MAPPER = (rs, rowNum) -> new KbDocument(
            new TenantId(UUID.fromString(rs.getString("tenant_id"))),
            UUID.fromString(rs.getString("id")),
            uuidOrNull(rs, "dataset_id"),
            rs.getString("title"),
            KbSourceType.valueOf(rs.getString("source_type")),
            rs.getString("source_ref"),
            rs.getInt("chunk_count"),
            rs.getString("created_by"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
            Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));

    private static final RowMapper<KbChunk> CHUNK_MAPPER = (rs, rowNum) -> new KbChunk(
            new TenantId(UUID.fromString(rs.getString("tenant_id"))),
            UUID.fromString(rs.getString("id")),
            uuidOrNull(rs, "dataset_id"),
            UUID.fromString(rs.getString("document_id")),
            rs.getString("title"),
            KbSourceType.valueOf(rs.getString("source_type")),
            rs.getInt("ordinal"),
            rs.getString("heading"),
            rs.getString("content"),
            parseVector(rs.getString("embedding")),
            rs.getInt("token_count"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")));

    private static final RowMapper<KbHit> HIT_MAPPER =
            (rs, rowNum) -> new KbHit(CHUNK_MAPPER.mapRow(rs, rowNum), rs.getDouble("score"));
}
