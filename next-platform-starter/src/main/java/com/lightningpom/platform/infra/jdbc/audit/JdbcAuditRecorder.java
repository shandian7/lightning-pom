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
package com.lightningpom.platform.infra.jdbc.audit;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditChainQuery;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditSourceIp;
import com.lightningpom.platform.controlplane.audit.AuditSourceAddress;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * Appends events into this service's hash chain and reads that chain back.
 *
 * <p>One instance is bound to one service. Its service name comes from {@code spring.application.name}
 * and is part of the primary key of both the head and the event table, so two services writing one
 * tenant contend on different head rows and own different sequences. The name is also bound into the
 * hash, so an event cannot be moved between services without breaking verification.
 *
 * <p>The sequence number comes from a dedicated head row, one per (service, tenant), allocated with an
 * upsert that increments it. The earlier design read the last {@code audit_event} row and inserted after
 * it; on InnoDB that means a next-key lock across an index range, and measurements put it at 41 deadlocks
 * per 40 appends with eight writers on one tenant and lost events by twenty-four. A single row to lock
 * and increment removes the range from the argument.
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
public final class JdbcAuditRecorder implements AuditRecorder, AuditChainQuery {

    private static final String ALLOCATE_HEAD_MYSQL =
            "INSERT INTO chain_head (service, tenant_id, seq, last_hash) VALUES (?, ?, 1, ?)"
                    + " ON DUPLICATE KEY UPDATE seq = seq + 1";

    private static final String ALLOCATE_HEAD_SQLITE =
            "INSERT INTO chain_head (service, tenant_id, seq, last_hash) VALUES (?, ?, 1, ?)"
                    + " ON CONFLICT (service, tenant_id) DO UPDATE SET seq = seq + 1";

    /**
     * The PostgreSQL spelling: {@code ON CONFLICT} like SQLite, but the increment is qualified with the table
     * name because an unqualified {@code seq} on the right-hand side would read as the proposed insert's
     * value rather than the stored one.
     */
    private static final String ALLOCATE_HEAD_POSTGRESQL =
            "INSERT INTO chain_head (service, tenant_id, seq, last_hash) VALUES (?, ?, 1, ?)"
                    + " ON CONFLICT (service, tenant_id) DO UPDATE SET seq = chain_head.seq + 1";

    private static final String SELECT_HEAD =
            "SELECT seq, last_hash FROM chain_head WHERE service = ? AND tenant_id = ?";

    private static final String RECORD_HEAD = "UPDATE chain_head SET last_hash = ? WHERE service = ? AND tenant_id = ?";

    private static final String COLUMNS = " (service, tenant_id, seq, event_id, actor, action, target, detail,"
            + " occurred_at_epoch_millis, prev_hash, hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String INSERT = "INSERT INTO audit_event" + COLUMNS;

    /** The relay request is written in the same local transaction as the chain row, never after commit. */
    private static final String INSERT_OUTBOX = "INSERT INTO audit_outbox" + COLUMNS;

    private static final String SELECT_AFTER =
            "SELECT seq, service, event_id, tenant_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_event WHERE service = ? AND tenant_id = ? AND seq > ?"
                    + " ORDER BY seq LIMIT ?";

    /**
     * The same projection walked backwards. {@code ORDER BY seq DESC} is what makes the newest row come back
     * first, and it is the only reason this method exists: with {@code SELECT_AFTER} alone, "the last page"
     * costs a reader every page before it.
     */
    private static final String SELECT_BEFORE =
            "SELECT seq, service, event_id, tenant_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_event WHERE service = ? AND tenant_id = ? AND seq < ?"
                    + " ORDER BY seq DESC LIMIT ?";

    private static final String SELECT_SERVICES =
            "SELECT DISTINCT service FROM audit_event WHERE tenant_id = ? ORDER BY service";

    private static final String SELECT_TRAIL =
            "SELECT seq, service, event_id, tenant_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_event WHERE tenant_id = ?"
                    + " ORDER BY occurred_at_epoch_millis DESC, service, seq DESC LIMIT ?";

    private final JdbcTemplate jdbc;
    private final String allocateHead;
    private final String service;

    public JdbcAuditRecorder(JdbcTemplate jdbc, DatabaseVendor vendor, String service) {
        if (service == null || service.isBlank()) {
            throw new IllegalArgumentException("audit recorder needs a service name");
        }
        this.jdbc = jdbc;
        this.service = service;
        this.allocateHead = switch (vendor) {
            case MYSQL -> ALLOCATE_HEAD_MYSQL;
            case SQLITE -> ALLOCATE_HEAD_SQLITE;
            case POSTGRESQL -> ALLOCATE_HEAD_POSTGRESQL;
        };
    }

    /**
     * The pre-split shape, kept for fixtures and standalone deployments that have no application name.
     * Such a recorder writes into the legacy chain marked {@code control-plane}, whose rows still hash
     * with the pre-split algorithm. A real service deployment always supplies its name through the
     * three-argument constructor.
     */
    public JdbcAuditRecorder(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this(jdbc, vendor, AuditChain.LEGACY_SERVICE);
    }

    @Override
    public void append(AuditEvent submitted) {
        AuditEvent event = withSource(submitted);
        String tenant = event.tenant().toString();
        jdbc.update(allocateHead, service, tenant, AuditChain.GENESIS);
        Head head = head(event.tenant());
        String hash = AuditChain.hashOf(head.seq(), service, event, head.hash());

        Object[] row = {
            service,
            tenant,
            head.seq(),
            event.id().toString(),
            event.actor(),
            event.action(),
            event.target(),
            event.detail(),
            event.occurredAt().toEpochMilli(),
            head.hash(),
            hash
        };
        jdbc.update(INSERT, row);
        jdbc.update(INSERT_OUTBOX, row);
        jdbc.update(RECORD_HEAD, hash, service, tenant);
    }

    /**
     * Adds the request's peer address to an event whose own detail names no source yet.
     *
     * <p>The pair is placed first so that the detail's existing ceiling can never cut the address off the
     * tail, and the event is replaced before hashing: the hash covers what is stored, so the chain verifies
     * against the enriched row exactly as against any other. A detail that already carries {@code source=} or
     * {@code clientIp=} is left alone - the sign-in and terminal paths record their own.
     */
    private static AuditEvent withSource(AuditEvent event) {
        Optional<String> bound = AuditSourceAddress.current();
        if (bound.isEmpty() || AuditSourceIp.fromDetail(event.detail()).isPresent()) {
            return event;
        }
        String source = AuditSourceAddress.sanitize(bound.get());
        if (source.isEmpty()) {
            return event;
        }
        String detail = event.detail().isBlank() ? "source=" + source : "source=" + source + " " + event.detail();
        if (detail.length() > AuditEvent.MAX_DETAIL_CHARS) {
            detail = detail.substring(0, AuditEvent.MAX_DETAIL_CHARS);
        }
        return new AuditEvent(
                event.id(), event.tenant(), event.actor(), event.action(), event.target(), detail, event.occurredAt());
    }

    @Override
    public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
        return chainAfter(service, tenant, seq, limit);
    }

    @Override
    public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
        return chainBefore(service, tenant, seq, limit);
    }

    @Override
    public List<AuditChainEntry> chainAfter(String chainService, TenantId tenant, long seq, int limit) {
        return jdbc.query(SELECT_AFTER, MAPPER, chainService, tenant.toString(), seq, limit);
    }

    @Override
    public List<AuditChainEntry> chainBefore(String chainService, TenantId tenant, long seq, int limit) {
        return jdbc.query(SELECT_BEFORE, MAPPER, chainService, tenant.toString(), seq, limit);
    }

    @Override
    public List<String> services(TenantId tenant) {
        return jdbc.queryForList(SELECT_SERVICES, String.class, tenant.toString());
    }

    @Override
    public List<AuditChainEntry> tenantTrail(TenantId tenant, int limit) {
        return jdbc.query(SELECT_TRAIL, MAPPER, tenant.toString(), limit);
    }

    private Head head(TenantId tenant) {
        return jdbc.query(SELECT_HEAD, MAPPER_HEAD, service, tenant.toString()).stream()
                .findFirst()
                .orElseThrow(() ->
                        new IllegalStateException("no chain head for service " + service + " and tenant " + tenant));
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
        return new AuditChainEntry(
                rs.getLong("seq"), rs.getString("service"), event, rs.getString("hash"), rs.getString("prev_hash"));
    };
}
