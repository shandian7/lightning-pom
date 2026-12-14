package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineChainConflictException;
import com.lightningpom.core.pipeline.PipelineChainEvent;
import com.lightningpom.core.pipeline.PipelineChainStore;
import com.lightningpom.core.pipeline.PipelineChainTrigger;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.infra.jdbc.ConstraintViolations;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** JDBC persistence for tenant-local chain edges and their durable dispatch outbox. */
public class JdbcPipelineChainStore implements PipelineChainStore {

    private static final String CHAIN_COLUMNS =
            "tenant_id, id, upstream_definition_id, downstream_definition_id, downstream_definition_version,"
                    + " parameter_mapping_json, on_status, when_expression, on_busy, queue_ttl_seconds, grant_id,"
                    + " enabled, created_by, created_at_epoch_millis, updated_by, updated_at_epoch_millis,"
                    + " deleted_at_epoch_millis";
    private static final String EVENT_COLUMNS =
            "tenant_id, id, chain_trigger_id, upstream_definition_id, downstream_definition_id, upstream_run_id,"
                    + " upstream_status, on_status, state, reason, downstream_run_id, attempts,"
                    + " next_attempt_at_epoch_millis, claim_token, claim_expires_at_epoch_millis,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";
    private static final String SELECT_CHAIN = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    private static final String SELECT_EDGE = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ? AND upstream_definition_id = ?"
            + " AND downstream_definition_id = ? AND on_status = ?";
    private static final String SELECT_CHAINS = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ?"
            + " AND (upstream_definition_id = ? OR downstream_definition_id = ?)"
            + " AND deleted_at_epoch_millis IS NULL ORDER BY created_at_epoch_millis, id";
    private static final String SELECT_GRAPH = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ? AND deleted_at_epoch_millis IS NULL ORDER BY id";
    private static final String SELECT_ENABLED = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ? AND upstream_definition_id = ?"
            + " AND enabled = TRUE AND deleted_at_epoch_millis IS NULL ORDER BY id";
    private static final String INSERT_CHAIN = "INSERT INTO pipeline_chain_trigger (" + CHAIN_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String RESTORE_CHAIN = "UPDATE pipeline_chain_trigger SET downstream_definition_id = ?,"
            + " downstream_definition_version = ?, parameter_mapping_json = ?, on_status = ?, when_expression = ?,"
            + " on_busy = ?, queue_ttl_seconds = ?, grant_id = ?, enabled = ?, updated_by = ?,"
            + " updated_at_epoch_millis = ?, deleted_at_epoch_millis = NULL"
            + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NOT NULL";
    private static final String UPDATE_CHAIN = "UPDATE pipeline_chain_trigger SET downstream_definition_id = ?,"
            + " downstream_definition_version = ?, parameter_mapping_json = ?, on_status = ?, when_expression = ?,"
            + " on_busy = ?, queue_ttl_seconds = ?, grant_id = ?, enabled = ?, updated_by = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND deleted_at_epoch_millis IS NULL";
    private static final String DELETE_CHAIN = "UPDATE pipeline_chain_trigger SET enabled = FALSE,"
            + " deleted_at_epoch_millis = ?, updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND deleted_at_epoch_millis IS NULL";
    private static final String SELECT_TERMINAL_RUNS = "SELECT " + JdbcPipelineRows.RUN_COLUMNS
            + " FROM pipeline_run WHERE chain_enqueued_at_epoch_millis IS NULL"
            + " AND status IN ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED')"
            + " AND ended_at_epoch_millis <= ?";
    private static final String TERMINAL_RUN_KEYSET =
            " AND (ended_at_epoch_millis > ? OR (ended_at_epoch_millis = ? AND id > ?))";
    private static final String MARK_CHAIN_ENQUEUED = "UPDATE pipeline_run SET chain_enqueued_at_epoch_millis = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND chain_enqueued_at_epoch_millis IS NULL"
            + " AND status IN ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED')";
    private static final String SELECT_EVENTS = "SELECT " + EVENT_COLUMNS
            + " FROM pipeline_chain_event WHERE tenant_id = ? AND upstream_run_id = ?"
            + " ORDER BY created_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?";
    private static final String COUNT_EVENTS =
            "SELECT COUNT(*) FROM pipeline_chain_event" + " WHERE tenant_id = ? AND upstream_run_id = ?";
    private static final String SELECT_CHAIN_EVENTS = "SELECT " + EVENT_COLUMNS
            + " FROM pipeline_chain_event WHERE tenant_id = ? AND chain_trigger_id = ?"
            + " ORDER BY created_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?";
    private static final String COUNT_CHAIN_EVENTS =
            "SELECT COUNT(*) FROM pipeline_chain_event WHERE tenant_id = ? AND chain_trigger_id = ?";
    private static final String SELECT_DUE_EVENTS = "SELECT " + EVENT_COLUMNS
            + " FROM pipeline_chain_event WHERE (state = 'PENDING' OR (state = 'CLAIMED'"
            + " AND claim_expires_at_epoch_millis <= ?))"
            + " AND (next_attempt_at_epoch_millis IS NULL OR next_attempt_at_epoch_millis <= ?)"
            + " ORDER BY created_at_epoch_millis, id LIMIT ?";
    private static final String CLAIM_DUE_MYSQL = SELECT_DUE_EVENTS + " FOR UPDATE SKIP LOCKED";
    private static final String INSERT_EVENT = "INSERT INTO pipeline_chain_event (" + EVENT_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String CLAIM_EVENT =
            "UPDATE pipeline_chain_event SET state = 'CLAIMED', attempts = attempts + 1,"
                    + " claim_token = ?, claim_expires_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND (state = 'PENDING' OR (state = 'CLAIMED'"
                    + " AND claim_expires_at_epoch_millis <= ?))"
                    + " AND (next_attempt_at_epoch_millis IS NULL OR next_attempt_at_epoch_millis <= ?)";
    private static final String DEFER_EVENT = "UPDATE pipeline_chain_event SET state = 'PENDING', claim_token = NULL,"
            + " claim_expires_at_epoch_millis = NULL, next_attempt_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    private static final String RETRY_EVENT = "UPDATE pipeline_chain_event SET state = 'PENDING', attempts = ?,"
            + " next_attempt_at_epoch_millis = ?, claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND state = 'CLAIMED' AND claim_token = ?";
    private static final String START_EVENT =
            "UPDATE pipeline_chain_event SET state = 'STARTED', downstream_run_id = ?,"
                    + " claim_token = NULL, claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    private static final String SKIP_EVENT = "UPDATE pipeline_chain_event SET state = 'SKIPPED', reason = ?,"
            + " claim_token = NULL, claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    private static final String FAIL_EVENT = "UPDATE pipeline_chain_event SET state = 'FAILED', reason = ?,"
            + " claim_token = NULL, claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    private static final String QUEUED_RUN_COUNT = "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ?"
            + " AND definition_id = ? AND status = 'QUEUED' AND queue_state = 'WAITING'";
    private static final String QUEUED_EVENT_COUNT = "SELECT COUNT(*) FROM pipeline_chain_event WHERE tenant_id = ?"
            + " AND downstream_definition_id = ? AND state IN ('PENDING','CLAIMED')";
    private static final String LOCK_DOWNSTREAM_MYSQL = "SELECT id FROM pipeline_definition"
            + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL FOR UPDATE";
    private static final String LOCK_DOWNSTREAM_SQLITE = "SELECT id FROM pipeline_definition"
            + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    private static final String DELETE_EVENTS = "DELETE FROM pipeline_chain_event WHERE created_at_epoch_millis < ?"
            + " AND state IN ('STARTED','SKIPPED','FAILED','EXPIRED')";
    private static final RowMapper<PipelineChainTrigger> CHAIN_MAPPER = (row, index) -> mapChain(row);
    private static final RowMapper<PipelineChainEvent> EVENT_MAPPER = (row, index) -> mapEvent(row);
    private static final ObjectMapper MAPPER = new ObjectMapper();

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
                    INSERT_CHAIN,
                    chain.tenantId().toString(),
                    chain.id().toString(),
                    chain.upstreamDefinitionId().toString(),
                    chain.downstreamDefinitionId().toString(),
                    chain.downstreamDefinitionVersion(),
                    MAPPER.writeValueAsString(chain.parameterMapping()),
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
                    instant(chain.deletedAt()));
            return chain;
        } catch (DataAccessException conflict) {
            if (!ConstraintViolations.isUniqueViolation(conflict)) {
                throw conflict;
            }
            int restored;
            try {
                restored = jdbc.update(
                        RESTORE_CHAIN,
                        chain.downstreamDefinitionId().toString(),
                        chain.downstreamDefinitionVersion(),
                        MAPPER.writeValueAsString(chain.parameterMapping()),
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
        return jdbc.query(SELECT_CHAIN, CHAIN_MAPPER, tenantId.toString(), chainId.toString()).stream()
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
                        SELECT_EDGE,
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
                SELECT_CHAINS, CHAIN_MAPPER, tenantId.toString(), definitionId.toString(), definitionId.toString());
    }

    @Override
    public List<PipelineChainTrigger> graph(UUID tenantId) {
        return jdbc.query(SELECT_GRAPH, CHAIN_MAPPER, tenantId.toString());
    }

    @Override
    public List<PipelineChainTrigger> enabledForUpstream(UUID tenantId, UUID upstreamDefinitionId) {
        return jdbc.query(SELECT_ENABLED, CHAIN_MAPPER, tenantId.toString(), upstreamDefinitionId.toString());
    }

    @Override
    public boolean update(PipelineChainTrigger chain) {
        try {
            return jdbc.update(
                            UPDATE_CHAIN,
                            chain.downstreamDefinitionId().toString(),
                            chain.downstreamDefinitionVersion(),
                            MAPPER.writeValueAsString(chain.parameterMapping()),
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
        return jdbc.update(DELETE_CHAIN, at.toEpochMilli(), at.toEpochMilli(), tenantId.toString(), chainId.toString())
                == 1;
    }

    @Override
    public List<PipelineRun> terminalRunsAwaitingChain(Instant now, Instant afterEndedAt, UUID afterId, int limit) {
        String sql = SELECT_TERMINAL_RUNS;
        List<Object> args = new ArrayList<>();
        args.add(now.toEpochMilli());
        if (afterEndedAt != null && afterId != null) {
            sql += TERMINAL_RUN_KEYSET;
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
                        MARK_CHAIN_ENQUEUED,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
    }

    @Override
    public PageResult<PipelineChainEvent> events(UUID tenantId, UUID upstreamRunId, PageRequest page) {
        Integer total = jdbc.queryForObject(COUNT_EVENTS, Integer.class, tenantId.toString(), upstreamRunId.toString());
        int count = total == null ? 0 : total;
        List<PipelineChainEvent> records = jdbc.query(
                SELECT_EVENTS, EVENT_MAPPER, tenantId.toString(), upstreamRunId.toString(), page.size(), page.offset());
        return PageResult.of(records, count, page);
    }

    @Override
    public PageResult<PipelineChainEvent> eventsForChain(UUID tenantId, UUID chainId, PageRequest page) {
        Integer total = jdbc.queryForObject(COUNT_CHAIN_EVENTS, Integer.class, tenantId.toString(), chainId.toString());
        int count = total == null ? 0 : total;
        List<PipelineChainEvent> records = jdbc.query(
                SELECT_CHAIN_EVENTS, EVENT_MAPPER, tenantId.toString(), chainId.toString(), page.size(), page.offset());
        return PageResult.of(records, count, page);
    }

    @Override
    public List<PipelineChainEvent> dueEvents(Instant now, int limit) {
        return jdbc.query(SELECT_DUE_EVENTS, EVENT_MAPPER, now.toEpochMilli(), now.toEpochMilli(), limit);
    }

    @Override
    public List<PipelineChainEvent> claimDueEvents(Instant now, Instant claimExpiresAt, int limit) {
        // MySQL and PostgreSQL both take FOR UPDATE SKIP LOCKED; SQLite has neither row locks nor the
        // clause, so it claims one event at a time.
        if (vendor != DatabaseVendor.SQLITE && transactions != null) {
            List<PipelineChainEvent> claimed = transactions.execute(_ -> claimMySql(now, claimExpiresAt, limit));
            return claimed == null ? List.of() : claimed;
        }
        List<PipelineChainEvent> claimed = new ArrayList<>();
        for (PipelineChainEvent event : dueEvents(now, limit)) {
            String token = UUID.randomUUID().toString();
            if (claimEvent(event.tenantId(), event.id(), token, claimExpiresAt, now)) {
                claimed.add(claimed(event, token, claimExpiresAt, now));
            }
        }
        return List.copyOf(claimed);
    }

    private List<PipelineChainEvent> claimMySql(Instant now, Instant claimExpiresAt, int limit) {
        List<PipelineChainEvent> due =
                jdbc.query(CLAIM_DUE_MYSQL, EVENT_MAPPER, now.toEpochMilli(), now.toEpochMilli(), limit);
        List<PipelineChainEvent> claimed = new ArrayList<>(due.size());
        for (PipelineChainEvent event : due) {
            String token = UUID.randomUUID().toString();
            if (jdbc.update(
                            CLAIM_EVENT,
                            token,
                            claimExpiresAt.toEpochMilli(),
                            now.toEpochMilli(),
                            event.tenantId().toString(),
                            event.id().toString(),
                            now.toEpochMilli(),
                            now.toEpochMilli())
                    == 1) {
                claimed.add(claimed(event, token, claimExpiresAt, now));
            }
        }
        return List.copyOf(claimed);
    }

    private static PipelineChainEvent claimed(
            PipelineChainEvent event, String token, Instant claimExpiresAt, Instant now) {
        return new PipelineChainEvent(
                event.tenantId(),
                event.id(),
                event.chainTriggerId(),
                event.upstreamDefinitionId(),
                event.downstreamDefinitionId(),
                event.upstreamRunId(),
                event.upstreamStatus(),
                event.onStatus(),
                PipelineChainEvent.State.CLAIMED,
                event.reason(),
                event.downstreamRunId(),
                event.attempts() + 1,
                event.nextAttemptAt(),
                token,
                claimExpiresAt,
                event.createdAt(),
                now);
    }

    @Override
    public boolean createEvent(PipelineChainEvent event) {
        try {
            return jdbc.update(
                            INSERT_EVENT,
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
                            instant(event.nextAttemptAt()),
                            event.claimToken(),
                            instant(event.claimExpiresAt()),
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
                        CLAIM_EVENT,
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
                        DEFER_EVENT,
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
                        RETRY_EVENT,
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
                        START_EVENT,
                        downstreamRunId.toString(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        eventId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean skipEvent(UUID tenantId, UUID eventId, String token, String reason, Instant now) {
        return jdbc.update(SKIP_EVENT, reason, now.toEpochMilli(), tenantId.toString(), eventId.toString(), token) == 1;
    }

    @Override
    public boolean failEvent(UUID tenantId, UUID eventId, String token, String reason, Instant now) {
        return jdbc.update(FAIL_EVENT, reason, now.toEpochMilli(), tenantId.toString(), eventId.toString(), token) == 1;
    }

    @Override
    public int queuedRunCount(UUID tenantId, UUID definitionId) {
        Integer count =
                jdbc.queryForObject(QUEUED_RUN_COUNT, Integer.class, tenantId.toString(), definitionId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public int queuedEventCount(UUID tenantId, UUID definitionId) {
        Integer count =
                jdbc.queryForObject(QUEUED_EVENT_COUNT, Integer.class, tenantId.toString(), definitionId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public boolean lockDownstream(UUID tenantId, UUID definitionId) {
        String sql = vendor == DatabaseVendor.SQLITE ? LOCK_DOWNSTREAM_SQLITE : LOCK_DOWNSTREAM_MYSQL;
        return !jdbc.queryForList(sql, String.class, tenantId.toString(), definitionId.toString())
                .isEmpty();
    }

    @Override
    public int deleteEventsBefore(Instant before) {
        return jdbc.update(DELETE_EVENTS, before.toEpochMilli());
    }

    private static PipelineChainTrigger mapChain(ResultSet row) throws SQLException {
        return new PipelineChainTrigger(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("upstream_definition_id")),
                UUID.fromString(row.getString("downstream_definition_id")),
                integer(row, "downstream_definition_version"),
                mapping(row.getString("parameter_mapping_json")),
                PipelineChainTrigger.OnStatus.valueOf(row.getString("on_status")),
                row.getString("when_expression"),
                PipelineChainTrigger.OnBusy.valueOf(row.getString("on_busy")),
                row.getInt("queue_ttl_seconds"),
                uuid(row, "grant_id"),
                row.getBoolean("enabled"),
                row.getString("created_by"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                row.getString("updated_by"),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")),
                instant(row, "deleted_at_epoch_millis"));
    }

    private static PipelineChainEvent mapEvent(ResultSet row) throws SQLException {
        return new PipelineChainEvent(
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("chain_trigger_id")),
                UUID.fromString(row.getString("upstream_definition_id")),
                UUID.fromString(row.getString("downstream_definition_id")),
                UUID.fromString(row.getString("upstream_run_id")),
                PipelineRunStatus.valueOf(row.getString("upstream_status")),
                PipelineChainTrigger.OnStatus.valueOf(row.getString("on_status")),
                PipelineChainEvent.State.valueOf(row.getString("state")),
                row.getString("reason"),
                uuid(row, "downstream_run_id"),
                row.getInt("attempts"),
                instant(row, "next_attempt_at_epoch_millis"),
                row.getString("claim_token"),
                instant(row, "claim_expires_at_epoch_millis"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    private static Map<String, String> mapping(String json) {
        try {
            JsonNode node = MAPPER.readTree(json);
            Map<String, String> values = new LinkedHashMap<>();
            node.properties()
                    .forEach(
                            entry -> values.put(entry.getKey(), entry.getValue().asString()));
            return Map.copyOf(values);
        } catch (JacksonException | IllegalArgumentException invalid) {
            throw new IllegalStateException("stored pipeline chain mapping is invalid", invalid);
        }
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    private static Integer integer(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static Long instant(Instant value) {
        return value == null ? null : value.toEpochMilli();
    }
}
