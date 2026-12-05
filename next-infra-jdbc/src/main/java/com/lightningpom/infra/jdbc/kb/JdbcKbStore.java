package com.lightningpom.infra.jdbc.kb;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.kb.KbChunk;
import com.lightningpom.core.kb.KbDocument;
import com.lightningpom.core.kb.KbEmbedding;
import com.lightningpom.core.kb.KbHit;
import com.lightningpom.core.kb.KbSourceType;
import com.lightningpom.core.kb.KbStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.PagedQuery;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The knowledge base rows. PostgreSQL reads the {@code vector(256)} column through pgvector's cosine operator and
 * lets HNSW order the candidates; MySQL and SQLite store a JSON array and this adapter ranks in the application.
 * Both paths return the same {@link KbHit} shape, so the mode comparison in the test bench is honest about score
 * and latency without branching in the API.
 */
public class JdbcKbStore implements KbStore {

    private static final String DOCUMENT_COLUMNS =
            "tenant_id, id, title, source_type, source_ref, chunk_count, created_by,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";

    private static final String CHUNK_COLUMNS =
            "c.tenant_id, c.id, c.document_id, d.title, d.source_type, c.ordinal, c.heading, c.content,"
                    + " c.embedding, c.token_count, c.created_at_epoch_millis";

    private static final String CHUNK_JOIN =
            " FROM kb_chunk c JOIN kb_document d ON d.tenant_id = c.tenant_id AND d.id = c.document_id";
    private static final String INSERT_DOCUMENT =
            "INSERT INTO kb_document (" + DOCUMENT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String INSERT_CHUNK =
            "INSERT INTO kb_chunk (tenant_id, id, document_id, ordinal, heading, content, embedding,"
                    + " token_count, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String INSERT_CHUNK_VECTOR =
            "INSERT INTO kb_chunk (tenant_id, id, document_id, ordinal, heading, content, embedding,"
                    + " token_count, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?, ?::vector, ?, ?)";

    private static final String DELETE_CHUNKS = "DELETE FROM kb_chunk WHERE tenant_id = ? AND document_id = ?";

    private static final String DELETE_DOCUMENT = "DELETE FROM kb_document WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_ALL_CHUNKS = "SELECT " + CHUNK_COLUMNS + CHUNK_JOIN + " WHERE c.tenant_id = ?";

    private static final String SEARCH_VECTOR = "SELECT " + CHUNK_COLUMNS
            + ", 1 - (c.embedding <=> ?::vector) AS score" + CHUNK_JOIN
            + " WHERE c.tenant_id = ? ORDER BY c.embedding <=> ?::vector LIMIT ?";

    private static final String SEARCH_TEXT = "SELECT " + CHUNK_COLUMNS
            + ", ts_rank_cd(to_tsvector('simple', c.content), plainto_tsquery('simple', ?)) AS score"
            + CHUNK_JOIN + " WHERE c.tenant_id = ? AND to_tsvector('simple', c.content)"
            + " @@ plainto_tsquery('simple', ?) ORDER BY score DESC LIMIT ?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final DatabaseVendor vendor;

    public JdbcKbStore(JdbcTemplate jdbc, TransactionTemplate transactions, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.vendor = vendor;
    }

    @Override
    public PageResult<KbDocument> pageDocuments(TenantId tenant, PageRequest request) {
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*) FROM kb_document WHERE tenant_id = ?",
                "SELECT " + DOCUMENT_COLUMNS + " FROM kb_document WHERE tenant_id = ?"
                        + " ORDER BY created_at_epoch_millis DESC LIMIT ? OFFSET ?",
                DOCUMENT_MAPPER,
                request,
                List.of(tenant.toString()));
    }

    @Override
    public void createDocument(KbDocument document, List<KbChunk> chunks) {
        transactions.executeWithoutResult(status -> {
            jdbc.update(
                    INSERT_DOCUMENT,
                    document.tenant().toString(),
                    document.id().toString(),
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
    public List<KbHit> searchVector(TenantId tenant, float[] query, int limit) {
        if (vendor == DatabaseVendor.POSTGRESQL) {
            return jdbc.query(
                    SEARCH_VECTOR, HIT_MAPPER, vectorLiteral(query), tenant.toString(), vectorLiteral(query), limit);
        }
        return inAppVector(tenant, query, limit);
    }

    @Override
    public List<KbHit> searchText(TenantId tenant, String query, int limit) {
        if (vendor == DatabaseVendor.POSTGRESQL) {
            List<KbHit> hits = jdbc.query(SEARCH_TEXT, HIT_MAPPER, query, tenant.toString(), query, limit);
            if (!hits.isEmpty()) {
                return hits;
            }
        }
        return inAppText(tenant, query, limit);
    }

    private List<KbHit> inAppVector(TenantId tenant, float[] query, int limit) {
        return jdbc.query(SELECT_ALL_CHUNKS, CHUNK_MAPPER, tenant.toString()).stream()
                .map(chunk -> new KbHit(chunk, KbEmbedding.cosine(query, chunk.embedding())))
                .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                .limit(limit)
                .toList();
    }

    private List<KbHit> inAppText(TenantId tenant, String query, int limit) {
        return jdbc.query(SELECT_ALL_CHUNKS, CHUNK_MAPPER, tenant.toString()).stream()
                .map(chunk -> new KbHit(chunk, KbEmbedding.lexical(query, chunk.content())))
                .filter(hit -> hit.score() > 0)
                .sorted(Comparator.comparingDouble(KbHit::score).reversed())
                .limit(limit)
                .toList();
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

    private static final RowMapper<KbDocument> DOCUMENT_MAPPER = (rs, rowNum) -> new KbDocument(
            new TenantId(UUID.fromString(rs.getString("tenant_id"))),
            UUID.fromString(rs.getString("id")),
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
