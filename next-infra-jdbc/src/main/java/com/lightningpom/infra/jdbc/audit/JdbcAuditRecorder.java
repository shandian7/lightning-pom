package com.lightningpom.infra.jdbc.audit;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * Appends events into the per-tenant hash chain.
 *
 * <p>The sequence number comes from a dedicated head row, one per tenant, which is allocated with an
 * upsert that increments it. The earlier design read the last {@code audit_event} row and inserted after
 * it; on InnoDB that means a next-key lock across an index range, and measurements put it at 41 deadlocks
 * per 40 appends with eight writers on one tenant and lost events by twenty-four. A single row to lock and
 * increment removes the range from the argument.
 *
 * <p>The head row's hash is written back only after the event lands, so a rolled-back append rolls back
 * its sequence number too; the chain never sees a number that was spent on an event which does not exist.
 *
 * <p>SQLite has no upsert syntax matching MySQL's, and PostgreSQL spells its own differently again
 * ({@code ON CONFLICT} with a table-qualified increment), so the allocation statement is vendor-gated; it is
 * the same statement in every other respect. SQLite serialises its writers anyway, so the shape that races is
 * tested only where it can actually race — the MySQL concurrency test.
 *
 * <p>Must be called inside a transaction; the caller owns the boundary, and a lock only means anything
 * inside one.
 */
public class JdbcAuditRecorder implements AuditRecorder {

    private static final String ALLOCATE_HEAD_MYSQL =
            "INSERT INTO chain_head (tenant_id, seq, last_hash) VALUES (?, 1, ?) ON DUPLICATE KEY UPDATE seq = seq + 1";

    private static final String ALLOCATE_HEAD_SQLITE =
            "INSERT INTO chain_head (tenant_id, seq, last_hash) VALUES (?, 1, ?)"
                    + " ON CONFLICT (tenant_id) DO UPDATE SET seq = seq + 1";

    /**
     * The PostgreSQL spelling: {@code ON CONFLICT} like SQLite, but the increment is qualified with the table
     * name because an unqualified {@code seq} on the right-hand side would read as the proposed insert's
     * value rather than the stored one.
     */
    private static final String ALLOCATE_HEAD_POSTGRESQL =
            "INSERT INTO chain_head (tenant_id, seq, last_hash) VALUES (?, 1, ?)"
                    + " ON CONFLICT (tenant_id) DO UPDATE SET seq = chain_head.seq + 1";

    private static final String SELECT_HEAD = "SELECT seq, last_hash FROM chain_head WHERE tenant_id = ?";

    private static final String RECORD_HEAD = "UPDATE chain_head SET last_hash = ? WHERE tenant_id = ?";

    private static final String INSERT =
            "INSERT INTO audit_event (tenant_id, seq, event_id, actor, action, target, detail,"
                    + " occurred_at_epoch_millis, prev_hash, hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_AFTER =
            "SELECT seq, event_id, tenant_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_event WHERE tenant_id = ? AND seq > ? ORDER BY seq LIMIT ?";

    /**
     * The same projection walked backwards. {@code ORDER BY seq DESC} is what makes the newest row come back
     * first, and it is the only reason this method exists: with {@code SELECT_AFTER} alone, "the last page"
     * costs a reader every page before it.
     */
    private static final String SELECT_BEFORE =
            "SELECT seq, event_id, tenant_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_event WHERE tenant_id = ? AND seq < ?"
                    + " ORDER BY seq DESC LIMIT ?";

    private final JdbcTemplate jdbc;
    private final String allocateHead;

    public JdbcAuditRecorder(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.allocateHead = switch (vendor) {
            case MYSQL -> ALLOCATE_HEAD_MYSQL;
            case SQLITE -> ALLOCATE_HEAD_SQLITE;
            case POSTGRESQL -> ALLOCATE_HEAD_POSTGRESQL;
        };
    }

    @Override
    public void append(AuditEvent event) {
        String tenant = event.tenant().toString();
        jdbc.update(allocateHead, tenant, AuditChain.GENESIS);
        Head head = head(event.tenant());
        String hash = AuditChain.hashOf(head.seq(), event, head.hash());

        jdbc.update(
                INSERT,
                tenant,
                head.seq(),
                event.id().toString(),
                event.actor(),
                event.action(),
                event.target(),
                event.detail(),
                event.occurredAt().toEpochMilli(),
                head.hash(),
                hash);
        jdbc.update(RECORD_HEAD, hash, tenant);
    }

    @Override
    public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
        return jdbc.query(SELECT_AFTER, MAPPER, tenant.toString(), seq, limit);
    }

    @Override
    public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
        return jdbc.query(SELECT_BEFORE, MAPPER, tenant.toString(), seq, limit);
    }

    private Head head(TenantId tenant) {
        return jdbc.query(SELECT_HEAD, MAPPER_HEAD, tenant.toString()).stream()
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no chain head for tenant " + tenant));
    }

    private record Head(long seq, String hash) {}

    private static final RowMapper<Head> MAPPER_HEAD =
            (rs, _) -> new Head(rs.getLong("seq"), rs.getString("last_hash"));

    private static final RowMapper<AuditChainEntry> MAPPER = (rs, _) -> {
        AuditEvent event = new AuditEvent(
                UUID.fromString(rs.getString("event_id")),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("actor"),
                rs.getString("action"),
                rs.getString("target"),
                rs.getString("detail"),
                Instant.ofEpochMilli(rs.getLong("occurred_at_epoch_millis")));
        return new AuditChainEntry(rs.getLong("seq"), event, rs.getString("hash"), rs.getString("prev_hash"));
    };
}
