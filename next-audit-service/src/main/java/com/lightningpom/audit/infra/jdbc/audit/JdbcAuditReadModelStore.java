package com.lightningpom.audit.infra.jdbc.audit;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditChainQuery;
import com.lightningpom.core.audit.AuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The audit read side: the same chain questions, answered from the materialized read model.
 *
 * <p>This never reads the writers' {@code audit_event} table. The relay copies committed outbox rows here,
 * so a query sees only events whose business transaction committed - the property the old direct read
 * could only assume.
 */
public final class JdbcAuditReadModelStore implements AuditChainQuery {

    private static final String SELECT_AFTER =
            "SELECT seq, service, event_id, tenant_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_read_event WHERE service = ? AND tenant_id = ? AND seq > ?"
                    + " ORDER BY seq LIMIT ?";

    private static final String SELECT_BEFORE =
            "SELECT seq, service, event_id, tenant_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_read_event WHERE service = ? AND tenant_id = ? AND seq < ?"
                    + " ORDER BY seq DESC LIMIT ?";

    private static final String SELECT_SERVICES =
            "SELECT DISTINCT service FROM audit_read_event WHERE tenant_id = ? ORDER BY service";

    private static final String SELECT_TRAIL =
            "SELECT seq, service, event_id, tenant_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_read_event WHERE tenant_id = ?"
                    + " ORDER BY occurred_at_epoch_millis DESC, service, seq DESC LIMIT ?";

    private static final RowMapper<AuditChainEntry> MAPPER = (rs, _) -> {
        AuditEvent event = new AuditEvent(
                UUID.fromString(rs.getString("event_id")),
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("actor"),
                rs.getString("action"),
                rs.getString("target"),
                rs.getString("detail"),
                Instant.ofEpochMilli(rs.getLong("occurred_at_epoch_millis")));
        return new AuditChainEntry(
                rs.getLong("seq"), rs.getString("service"), event, rs.getString("hash"), rs.getString("prev_hash"));
    };

    private final JdbcTemplate jdbc;
    private final AuditOutboxRelay relay;

    public JdbcAuditReadModelStore(JdbcTemplate jdbc, AuditOutboxRelay relay) {
        this.jdbc = jdbc;
        this.relay = relay;
    }

    /** Read-your-writes: an operator page must not miss an event only because the scheduled pass is late. */
    private void catchUp() {
        relay.drain();
    }

    @Override
    public List<AuditChainEntry> chainAfter(String chainService, TenantId tenant, long seq, int limit) {
        catchUp();
        return jdbc.query(SELECT_AFTER, MAPPER, chainService, tenant.toString(), seq, limit);
    }

    @Override
    public List<AuditChainEntry> chainBefore(String chainService, TenantId tenant, long seq, int limit) {
        catchUp();
        return jdbc.query(SELECT_BEFORE, MAPPER, chainService, tenant.toString(), seq, limit);
    }

    @Override
    public List<String> services(TenantId tenant) {
        catchUp();
        return jdbc.queryForList(SELECT_SERVICES, String.class, tenant.toString());
    }

    @Override
    public List<AuditChainEntry> tenantTrail(TenantId tenant, int limit) {
        catchUp();
        return jdbc.query(SELECT_TRAIL, MAPPER, tenant.toString(), limit);
    }
}
