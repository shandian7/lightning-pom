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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.pipeline.core.pipeline.PipelineChainConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** JDBC persistence for tenant-local chain edges and their durable dispatch outbox. */
public class JdbcPipelineChainStore implements PipelineChainStore {

    private static final RowMapper<PipelineChainTrigger> CHAIN_MAPPER = (row, index) -> JdbcChainRows.mapChain(row);
    private static final RowMapper<PipelineChainEvent> EVENT_MAPPER = (row, index) -> JdbcChainRows.mapEvent(row);

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;
    private final TransactionTemplate transactions;

    public JdbcPipelineChainStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this(jdbc, vendor, null);
    }

    public JdbcPipelineChainStore(
            JdbcTemplate jdbc, DatabaseVendor vendor, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.vendor = vendor;
        this.transactions = transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    @Override
    public PipelineChainTrigger create(PipelineChainTrigger chain) {
        try {
            jdbc.update(
                    JdbcChainSql.INSERT_CHAIN,
                    chain.tenantId().toString(),
                    chain.id().toString(),
                    chain.upstreamDefinitionId().toString(),
                    chain.downstreamDefinitionId().toString(),
                    chain.downstreamDefinitionVersion(),
                    JdbcChainRows.MAPPER.writeValueAsString(chain.parameterMapping()),
                    chain.onStatus().name(),
                    chain.whenExpression(),
                    chain.onBusy().name(),
                    chain.queueTtlSeconds(),
                    chain.grantId() == null ? null : chain.grantId().toString(),
                    chain.enabled(),
                    chain.createdBy(),
                    chain.createdAt().toEpochMilli(),
                    chain.updatedBy(),
                    chain.updatedAt().toEpochMilli(),
                    JdbcChainRows.instant(chain.deletedAt()));
            return chain;
        } catch (DataAccessException conflict) {
            if (!ConstraintViolations.isUniqueViolation(conflict)) {
                throw conflict;
            }
            int restored;
            try {
                restored = jdbc.update(
                        JdbcChainSql.RESTORE_CHAIN,
                        chain.downstreamDefinitionId().toString(),
                        chain.downstreamDefinitionVersion(),
                        JdbcChainRows.MAPPER.writeValueAsString(chain.parameterMapping()),
                        chain.onStatus().name(),
                        chain.whenExpression(),
                        chain.onBusy().name(),
                        chain.queueTtlSeconds(),
                        null,
                        chain.enabled(),
                        chain.updatedBy(),
                        chain.updatedAt().toEpochMilli(),
                        chain.tenantId().toString(),
                        chain.id().toString());
            } catch (DataAccessException restoreConflict) {
                if (ConstraintViolations.isUniqueViolation(restoreConflict)) {
                    throw new PipelineChainConflictException("pipeline chain edge already exists");
                }
                throw restoreConflict;
            }
            if (restored != 1) {
                throw new PipelineChainConflictException("pipeline chain edge already exists");
            }
            return chain;
        }
    }

    @Override
    public Optional<PipelineChainTrigger> find(UUID tenantId, UUID chainId) {
        return jdbc.query(JdbcChainSql.SELECT_CHAIN, CHAIN_MAPPER, tenantId.toString(), chainId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineChainTrigger> findByEdge(
            UUID tenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            PipelineChainTrigger.OnStatus onStatus) {
        return jdbc
                .query(
                        JdbcChainSql.SELECT_EDGE,
                        CHAIN_MAPPER,
                        tenantId.toString(),
                        upstreamDefinitionId.toString(),
                        downstreamDefinitionId.toString(),
                        onStatus.name())
                .stream()
                .findFirst();
    }

    @Override
    public List<PipelineChainTrigger> chains(UUID tenantId, UUID definitionId) {
        return jdbc.query(
                JdbcChainSql.SELECT_CHAINS,
                CHAIN_MAPPER,
                tenantId.toString(),
                definitionId.toString(),
                definitionId.toString());
    }

    @Override
    public List<PipelineChainTrigger> graph(UUID tenantId) {
        return jdbc.query(JdbcChainSql.SELECT_GRAPH, CHAIN_MAPPER, tenantId.toString());
    }

    @Override
    public List<PipelineChainTrigger> enabledForUpstream(UUID tenantId, UUID upstreamDefinitionId) {
        return jdbc.query(
                JdbcChainSql.SELECT_ENABLED, CHAIN_MAPPER, tenantId.toString(), upstreamDefinitionId.toString());
    }

    @Override
    public boolean update(PipelineChainTrigger chain) {
        try {
            return jdbc.update(
                            JdbcChainSql.UPDATE_CHAIN,
                            chain.downstreamDefinitionId().toString(),
                            chain.downstreamDefinitionVersion(),
                            JdbcChainRows.MAPPER.writeValueAsString(chain.parameterMapping()),
                            chain.onStatus().name(),
                            chain.whenExpression(),
                            chain.onBusy().name(),
                            chain.queueTtlSeconds(),
                            chain.grantId() == null ? null : chain.grantId().toString(),
                            chain.enabled(),
                            chain.updatedBy(),
                            chain.updatedAt().toEpochMilli(),
                            chain.tenantId().toString(),
                            chain.id().toString())
                    == 1;
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                throw new PipelineChainConflictException("pipeline chain edge already exists");
            }
            throw conflict;
        }
    }

    @Override
    public boolean delete(UUID tenantId, UUID chainId, Instant at) {
        return jdbc.update(
                        JdbcChainSql.DELETE_CHAIN,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        chainId.toString())
                == 1;
    }

    @Override
    public List<PipelineRun> terminalRunsAwaitingChain(Instant now, Instant afterEndedAt, UUID afterId, int limit) {
        String sql = JdbcChainSql.SELECT_TERMINAL_RUNS;
        List<Object> args = new ArrayList<>();
        args.add(now.toEpochMilli());
        if (afterEndedAt != null && afterId != null) {
            sql += JdbcChainSql.TERMINAL_RUN_KEYSET;
            args.add(afterEndedAt.toEpochMilli());
            args.add(afterEndedAt.toEpochMilli());
            args.add(afterId.toString());
        }
        sql += " ORDER BY ended_at_epoch_millis, id LIMIT ?";
        args.add(limit);
        return jdbc.query(sql, JdbcPipelineRows::mapRun, args.toArray());
    }

    @Override
    public boolean markChainEnqueued(UUID tenantId, UUID runId, Instant at) {
        return jdbc.update(
                        JdbcChainSql.MARK_CHAIN_ENQUEUED,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
    }

    @Override
    public PageResult<PipelineChainEvent> events(UUID tenantId, UUID upstreamRunId, PageRequest page) {
        Integer total = jdbc.queryForObject(
                JdbcChainSql.COUNT_EVENTS, Integer.class, tenantId.toString(), upstreamRunId.toString());
        int count = total == null ? 0 : total;
        List<PipelineChainEvent> records = jdbc.query(
                JdbcChainSql.SELECT_EVENTS,
                EVENT_MAPPER,
                tenantId.toString(),
                upstreamRunId.toString(),
                page.size(),
                page.offset());
        return PageResult.of(records, count, page);
    }

    @Override
    public PageResult<PipelineChainEvent> eventsForChain(UUID tenantId, UUID chainId, PageRequest page) {
        Integer total = jdbc.queryForObject(
                JdbcChainSql.COUNT_CHAIN_EVENTS, Integer.class, tenantId.toString(), chainId.toString());
        int count = total == null ? 0 : total;
        List<PipelineChainEvent> records = jdbc.query(
                JdbcChainSql.SELECT_CHAIN_EVENTS,
                EVENT_MAPPER,
                tenantId.toString(),
                chainId.toString(),
                page.size(),
                page.offset());
        return PageResult.of(records, count, page);
    }

    @Override
    public List<PipelineChainEvent> dueEvents(Instant now, int limit) {
        return jdbc.query(JdbcChainSql.SELECT_DUE_EVENTS, EVENT_MAPPER, now.toEpochMilli(), now.toEpochMilli(), limit);
    }

    @Override
    public List<PipelineChainEvent> claimDueEvents(Instant now, Instant claimExpiresAt, int limit) {
        // MySQL and PostgreSQL both take FOR UPDATE SKIP LOCKED; SQLite has neither row locks nor the
        // clause, so it claims one event at a time.
        if (vendor != DatabaseVendor.SQLITE && transactions != null) {
            List<PipelineChainEvent> claimed =
                    transactions.execute(_ -> JdbcChainRows.claimMySql(jdbc, EVENT_MAPPER, now, claimExpiresAt, limit));
            return claimed == null ? List.of() : claimed;
        }
        List<PipelineChainEvent> claimed = new ArrayList<>();
        for (PipelineChainEvent event : dueEvents(now, limit)) {
            String token = UUID.randomUUID().toString();
            if (claimEvent(event.tenantId(), event.id(), token, claimExpiresAt, now)) {
                claimed.add(JdbcChainRows.claimed(event, token, claimExpiresAt, now));
            }
        }
        return List.copyOf(claimed);
    }

    @Override
    public boolean createEvent(PipelineChainEvent event) {
        try {
            return jdbc.update(
                            JdbcChainSql.INSERT_EVENT,
                            event.tenantId().toString(),
                            event.id().toString(),
                            event.chainTriggerId().toString(),
                            event.upstreamDefinitionId().toString(),
                            event.downstreamDefinitionId().toString(),
                            event.upstreamRunId().toString(),
                            event.upstreamStatus().name(),
                            event.onStatus().name(),
                            event.state().name(),
                            event.reason(),
                            event.downstreamRunId() == null
                                    ? null
                                    : event.downstreamRunId().toString(),
                            event.attempts(),
                            JdbcChainRows.instant(event.nextAttemptAt()),
                            event.claimToken(),
                            JdbcChainRows.instant(event.claimExpiresAt()),
                            event.createdAt().toEpochMilli(),
                            event.updatedAt().toEpochMilli())
                    == 1;
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                return false;
            }
            throw conflict;
        }
    }

    @Override
    public boolean claimEvent(UUID tenantId, UUID eventId, String token, Instant expiresAt, Instant now) {
        return jdbc.update(
                        JdbcChainSql.CLAIM_EVENT,
                        token,
                        expiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        eventId.toString(),
                        now.toEpochMilli(),
                        now.toEpochMilli())
                == 1;
    }

    @Override
    public boolean deferEvent(UUID tenantId, UUID eventId, String token, Instant nextAttemptAt, Instant now) {
        return jdbc.update(
                        JdbcChainSql.DEFER_EVENT,
                        nextAttemptAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        eventId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean retryEvent(
            UUID tenantId, UUID eventId, String token, int attempts, Instant nextAttemptAt, Instant now) {
        return jdbc.update(
                        JdbcChainSql.RETRY_EVENT,
                        attempts,
                        nextAttemptAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        eventId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean startEvent(UUID tenantId, UUID eventId, String token, UUID downstreamRunId, Instant now) {
        return jdbc.update(
                        JdbcChainSql.START_EVENT,
                        downstreamRunId.toString(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        eventId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean skipEvent(UUID tenantId, UUID eventId, String token, String reason, Instant now) {
        return jdbc.update(
                        JdbcChainSql.SKIP_EVENT,
                        reason,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        eventId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean failEvent(UUID tenantId, UUID eventId, String token, String reason, Instant now) {
        return jdbc.update(
                        JdbcChainSql.FAIL_EVENT,
                        reason,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        eventId.toString(),
                        token)
                == 1;
    }

    @Override
    public int queuedRunCount(UUID tenantId, UUID definitionId) {
        Integer count = jdbc.queryForObject(
                JdbcChainSql.QUEUED_RUN_COUNT, Integer.class, tenantId.toString(), definitionId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public int queuedEventCount(UUID tenantId, UUID definitionId) {
        Integer count = jdbc.queryForObject(
                JdbcChainSql.QUEUED_EVENT_COUNT, Integer.class, tenantId.toString(), definitionId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public boolean lockDownstream(UUID tenantId, UUID definitionId) {
        return JdbcChainRows.lockDownstream(jdbc, vendor, tenantId, definitionId);
    }

    @Override
    public int deleteEventsBefore(Instant before) {
        return jdbc.update(JdbcChainSql.DELETE_EVENTS, before.toEpochMilli());
    }
}
