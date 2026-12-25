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
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * JDBC persistence for the per-tenant mirror rows of a cross-tenant pipeline grant. There is no soft
 * delete on purpose: a revoked grant keeps its row with {@code enabled = FALSE} so both tenants can
 * still see the authorization's history.
 */
public class JdbcPipelineGrantStore implements PipelineGrantStore {

    private static final String GRANT_COLUMNS =
            "tenant_id, id, direction, counterparty_tenant_id, upstream_definition_id,"
                    + " downstream_definition_id, scopes_json, enabled, expires_at_epoch_millis,"
                    + " created_by, approved_by, created_at_epoch_millis, updated_at_epoch_millis";
    private static final String INSERT_GRANT =
            "INSERT INTO pipeline_grant (" + GRANT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String SELECT_GRANT =
            "SELECT " + GRANT_COLUMNS + " FROM pipeline_grant WHERE tenant_id = ? AND id = ?";
    private static final String SELECT_SCOPE = "SELECT " + GRANT_COLUMNS
            + " FROM pipeline_grant WHERE tenant_id = ? AND direction = ? AND counterparty_tenant_id = ?"
            + " AND upstream_definition_id = ? AND downstream_definition_id = ?";
    private static final String SELECT_FOR_COUNTERPARTY =
            "SELECT " + GRANT_COLUMNS + " FROM pipeline_grant WHERE counterparty_tenant_id = ? AND id = ?";
    private static final String SELECT_BY_UPSTREAM = "SELECT " + GRANT_COLUMNS
            + " FROM pipeline_grant WHERE tenant_id = ? AND direction = 'OUTBOUND'"
            + " AND counterparty_tenant_id = ? AND upstream_definition_id = ?";
    private static final String SELECT_OUTBOUND_PAIR = "SELECT " + GRANT_COLUMNS
            + " FROM pipeline_grant WHERE tenant_id = ? AND direction = 'OUTBOUND'"
            + " AND upstream_definition_id = ? AND downstream_definition_id = ?";
    private static final String GRANT_FILTERS = " ORDER BY created_at_epoch_millis DESC, id LIMIT ? OFFSET ?";
    private static final String SELECT_GRANTS =
            "SELECT " + GRANT_COLUMNS + " FROM pipeline_grant WHERE tenant_id = ?" + GRANT_FILTERS;
    private static final String SELECT_GRANTS_DIRECTION =
            "SELECT " + GRANT_COLUMNS + " FROM pipeline_grant WHERE tenant_id = ? AND direction = ?" + GRANT_FILTERS;
    private static final String SELECT_GRANTS_COUNTERPARTY = "SELECT " + GRANT_COLUMNS
            + " FROM pipeline_grant WHERE tenant_id = ? AND counterparty_tenant_id = ?" + GRANT_FILTERS;
    private static final String SELECT_GRANTS_DIRECTION_COUNTERPARTY =
            "SELECT " + GRANT_COLUMNS + " FROM pipeline_grant WHERE tenant_id = ? AND direction = ?"
                    + " AND counterparty_tenant_id = ?" + GRANT_FILTERS;
    private static final String COUNT_GRANTS = "SELECT COUNT(*) FROM pipeline_grant WHERE tenant_id = ?";
    private static final String COUNT_GRANTS_DIRECTION =
            "SELECT COUNT(*) FROM pipeline_grant WHERE tenant_id = ? AND direction = ?";
    private static final String COUNT_GRANTS_COUNTERPARTY =
            "SELECT COUNT(*) FROM pipeline_grant WHERE tenant_id = ? AND counterparty_tenant_id = ?";
    private static final String COUNT_GRANTS_DIRECTION_COUNTERPARTY =
            "SELECT COUNT(*) FROM pipeline_grant WHERE tenant_id = ? AND direction = ?"
                    + " AND counterparty_tenant_id = ?";
    private static final String UPDATE_GRANT =
            "UPDATE pipeline_grant SET enabled = ?, approved_by = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ?";
    private static final RowMapper<PipelineGrant> GRANT_MAPPER = (row, index) -> mapGrant(row);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;

    public JdbcPipelineGrantStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.vendor = vendor;
    }

    @Override
    public PipelineGrant create(PipelineGrant grant) {
        try {
            jdbc.update(
                    INSERT_GRANT,
                    grant.tenantId().toString(),
                    grant.id().toString(),
                    grant.direction().name(),
                    grant.counterpartyTenantId().toString(),
                    grant.upstreamDefinitionId().toString(),
                    grant.downstreamDefinitionId().toString(),
                    MAPPER.writeValueAsString(
                            grant.scopes().stream().map(Enum::name).sorted().toList()),
                    grant.enabled(),
                    grant.expiresAt() == null ? null : grant.expiresAt().toEpochMilli(),
                    grant.createdBy(),
                    grant.approvedBy(),
                    grant.createdAt().toEpochMilli(),
                    grant.updatedAt().toEpochMilli());
            return grant;
        } catch (DataAccessException conflict) {
            if (!ConstraintViolations.isUniqueViolation(conflict)) {
                throw conflict;
            }
            throw new PipelineGrantInvalidException("a grant for this pair already exists");
        } catch (JacksonException serialization) {
            throw new IllegalStateException("grant scopes could not be serialized", serialization);
        }
    }

    @Override
    public Optional<PipelineGrant> find(UUID tenantId, UUID grantId) {
        return jdbc.query(SELECT_GRANT, GRANT_MAPPER, tenantId.toString(), grantId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineGrant> findForUpdate(UUID tenantId, UUID grantId) {
        String sql = SELECT_GRANT + (vendor == DatabaseVendor.SQLITE ? "" : " FOR UPDATE");
        return jdbc.query(sql, GRANT_MAPPER, tenantId.toString(), grantId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineGrant> findByScope(
            UUID tenantId,
            PipelineGrant.Direction direction,
            UUID counterpartyTenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId) {
        return jdbc
                .query(
                        SELECT_SCOPE,
                        GRANT_MAPPER,
                        tenantId.toString(),
                        direction.name(),
                        counterpartyTenantId.toString(),
                        upstreamDefinitionId.toString(),
                        downstreamDefinitionId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineGrant> findByCounterparty(UUID counterpartyTenantId, UUID grantId) {
        return jdbc
                .query(SELECT_FOR_COUNTERPARTY, GRANT_MAPPER, counterpartyTenantId.toString(), grantId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineGrant> findOutbound(UUID tenantId, UUID upstreamDefinitionId, UUID downstreamDefinitionId) {
        return jdbc
                .query(
                        SELECT_OUTBOUND_PAIR,
                        GRANT_MAPPER,
                        tenantId.toString(),
                        upstreamDefinitionId.toString(),
                        downstreamDefinitionId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public List<PipelineGrant> findByUpstream(UUID tenantId, UUID counterpartyTenantId, UUID upstreamDefinitionId) {
        return jdbc.query(
                SELECT_BY_UPSTREAM,
                GRANT_MAPPER,
                tenantId.toString(),
                counterpartyTenantId.toString(),
                upstreamDefinitionId.toString());
    }

    @Override
    public PageResult<PipelineGrant> grants(
            UUID tenantId, PipelineGrant.Direction direction, UUID counterpartyTenantId, PageRequest page) {
        // Four statement shapes, one per filter combination: the tenant-scope scan reads only constants,
        // so the filters live in the SQL text, never in a runtime-built fragment.
        boolean byDirection = direction != null;
        boolean byCounterparty = counterpartyTenantId != null;
        String countSql;
        String selectSql;
        if (byDirection && byCounterparty) {
            countSql = COUNT_GRANTS_DIRECTION_COUNTERPARTY;
            selectSql = SELECT_GRANTS_DIRECTION_COUNTERPARTY;
        } else if (byDirection) {
            countSql = COUNT_GRANTS_DIRECTION;
            selectSql = SELECT_GRANTS_DIRECTION;
        } else if (byCounterparty) {
            countSql = COUNT_GRANTS_COUNTERPARTY;
            selectSql = SELECT_GRANTS_COUNTERPARTY;
        } else {
            countSql = COUNT_GRANTS;
            selectSql = SELECT_GRANTS;
        }
        List<Object> args = new ArrayList<>(List.of(tenantId.toString()));
        if (byDirection) {
            args.add(direction.name());
        }
        if (byCounterparty) {
            args.add(counterpartyTenantId.toString());
        }
        Integer total = jdbc.queryForObject(countSql, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.size());
        pageArgs.add(page.offset());
        List<PipelineGrant> records = jdbc.query(selectSql, GRANT_MAPPER, pageArgs.toArray());
        return PageResult.of(records, total == null ? 0 : total, page);
    }

    @Override
    public boolean update(PipelineGrant grant) {
        return jdbc.update(
                        UPDATE_GRANT,
                        grant.enabled(),
                        grant.approvedBy(),
                        grant.updatedAt().toEpochMilli(),
                        grant.tenantId().toString(),
                        grant.id().toString())
                == 1;
    }

    private static PipelineGrant mapGrant(ResultSet row) throws SQLException {
        UUID tenantId = UUID.fromString(row.getString("tenant_id"));
        UUID counterpartyTenantId = UUID.fromString(row.getString("counterparty_tenant_id"));
        long expiresAtMillis = row.getLong("expires_at_epoch_millis");
        Long expiresAt = row.wasNull() ? null : expiresAtMillis;
        return new PipelineGrant(
                UUID.fromString(row.getString("id")),
                tenantId,
                PipelineGrant.Direction.valueOf(row.getString("direction")),
                counterpartyTenantId,
                UUID.fromString(row.getString("upstream_definition_id")),
                UUID.fromString(row.getString("downstream_definition_id")),
                scopes(row.getString("scopes_json")),
                row.getBoolean("enabled"),
                expiresAt == null ? null : Instant.ofEpochMilli(expiresAt),
                row.getString("created_by"),
                row.getString("approved_by"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    private static Set<PipelineGrant.Scope> scopes(String json) {
        try {
            Set<PipelineGrant.Scope> scopes =
                    new LinkedHashSet<>(List.of(MAPPER.readValue(json, PipelineGrant.Scope[].class)));
            if (scopes.isEmpty()) {
                throw new PipelineGrantInvalidException("a grant row without scopes is unreadable");
            }
            return scopes;
        } catch (JacksonException _) {
            throw new PipelineGrantInvalidException("grant scopes_json is not a scope array");
        }
    }
}
