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

import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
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
 * JDBC persistence for template shares. Rows stay in the template owner's tenant; the recipient reads
 * and approves by {@code grantee_tenant_id}, which is the one column that is allowed to appear without a
 * {@code tenant_id} predicate (the scope column is the key). Revocation names either side explicitly.
 */
public class JdbcPipelineTemplateShareStore implements PipelineTemplateShareStore {

    private static final String COLUMNS = "tenant_id, id, template_id, grantee_tenant_id, scopes_json, enabled,"
            + " expires_at_epoch_millis, created_by, approved_by, created_at_epoch_millis,"
            + " updated_at_epoch_millis";
    private static final String INSERT_SHARE =
            "INSERT INTO pipeline_template_share (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String SELECT_ACROSS = "SELECT " + COLUMNS
            + " FROM pipeline_template_share WHERE id = ? AND (tenant_id = ? OR grantee_tenant_id = ?)";
    private static final String SELECT_RECEIVED =
            "SELECT " + COLUMNS + " FROM pipeline_template_share WHERE grantee_tenant_id = ? AND id = ?";
    private static final String SELECT_PAIR = "SELECT " + COLUMNS
            + " FROM pipeline_template_share WHERE tenant_id = ? AND template_id = ? AND grantee_tenant_id = ?";
    private static final String SELECT_VISIBLE_FOR_GRANTEE = "SELECT " + COLUMNS
            + " FROM pipeline_template_share WHERE grantee_tenant_id = ? AND template_id = ?"
            + " AND enabled = 1 AND approved_by IS NOT NULL"
            + " AND (expires_at_epoch_millis IS NULL OR expires_at_epoch_millis > ?)"
            + " ORDER BY updated_at_epoch_millis DESC, id LIMIT 1";
    private static final String ORDER = " ORDER BY created_at_epoch_millis DESC, id";
    private static final String SELECT_OUTBOUND =
            "SELECT " + COLUMNS + " FROM pipeline_template_share WHERE tenant_id = ?" + ORDER;
    private static final String SELECT_INBOUND =
            "SELECT " + COLUMNS + " FROM pipeline_template_share WHERE grantee_tenant_id = ?" + ORDER;

    private static final String COUNT_FOR_TEMPLATE =
            "SELECT COUNT(*) FROM pipeline_template_share" + " WHERE tenant_id = ? AND template_id = ? AND enabled = 1";
    private static final String APPROVE_SHARE = "UPDATE pipeline_template_share"
            + " SET approved_by = ?, updated_at_epoch_millis = ?"
            + " WHERE id = ? AND grantee_tenant_id = ? AND approved_by IS NULL AND enabled = 1";
    private static final String REVOKE_SHARE = "UPDATE pipeline_template_share"
            + " SET enabled = 0, updated_at_epoch_millis = ?"
            + " WHERE id = ? AND (tenant_id = ? OR grantee_tenant_id = ?) AND enabled = 1";

    private static final RowMapper<PipelineTemplateShare> ROW = (row, index) -> map(row);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JdbcTemplate jdbc;

    public JdbcPipelineTemplateShareStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public PipelineTemplateShare create(PipelineTemplateShare share) {
        try {
            jdbc.update(
                    INSERT_SHARE,
                    share.tenantId().toString(),
                    share.id().toString(),
                    share.templateId().toString(),
                    share.granteeTenantId().toString(),
                    MAPPER.writeValueAsString(
                            share.scopes().stream().map(Enum::name).sorted().toList()),
                    share.enabled(),
                    share.expiresAt() == null ? null : share.expiresAt().toEpochMilli(),
                    share.createdBy(),
                    share.approvedBy(),
                    share.createdAt().toEpochMilli(),
                    share.updatedAt().toEpochMilli());
            return share;
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                throw new com.lightningpom.core.pipeline.PipelineConflictException(
                        "this template is already shared with that tenant", null);
            }
            throw conflict;
        } catch (JacksonException serialization) {
            throw new IllegalStateException("template share scopes could not be serialized", serialization);
        }
    }

    @Override
    public Optional<PipelineTemplateShare> findAcrossSides(UUID tenantId, UUID shareId) {
        return jdbc.query(SELECT_ACROSS, ROW, shareId.toString(), tenantId.toString(), tenantId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineTemplateShare> findReceived(UUID granteeTenantId, UUID shareId) {
        return jdbc.query(SELECT_RECEIVED, ROW, granteeTenantId.toString(), shareId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineTemplateShare> findByPair(UUID tenantId, UUID templateId, UUID granteeTenantId) {
        return jdbc
                .query(SELECT_PAIR, ROW, tenantId.toString(), templateId.toString(), granteeTenantId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineTemplateShare> findVisibleForGrantee(UUID granteeTenantId, UUID templateId, Instant now) {
        return jdbc
                .query(
                        SELECT_VISIBLE_FOR_GRANTEE,
                        ROW,
                        granteeTenantId.toString(),
                        templateId.toString(),
                        now.toEpochMilli())
                .stream()
                .findFirst();
    }

    @Override
    public List<PipelineTemplateShare> shares(UUID tenantId, Direction direction) {
        String select = direction == Direction.INBOUND ? SELECT_INBOUND : SELECT_OUTBOUND;
        return jdbc.query(select, ROW, tenantId.toString());
    }

    @Override
    public int countForTemplate(UUID tenantId, UUID templateId) {
        Integer count =
                jdbc.queryForObject(COUNT_FOR_TEMPLATE, Integer.class, tenantId.toString(), templateId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public boolean approve(UUID granteeTenantId, UUID shareId, String approver, Instant now) {
        return jdbc.update(APPROVE_SHARE, approver, now.toEpochMilli(), shareId.toString(), granteeTenantId.toString())
                == 1;
    }

    @Override
    public boolean revoke(UUID tenantId, UUID shareId, Instant now) {
        return jdbc.update(
                        REVOKE_SHARE, now.toEpochMilli(), shareId.toString(), tenantId.toString(), tenantId.toString())
                == 1;
    }

    private static PipelineTemplateShare map(ResultSet row) throws SQLException {
        long expiresAtMillis = row.getLong("expires_at_epoch_millis");
        Long expiresAt = row.wasNull() ? null : expiresAtMillis;
        return new PipelineTemplateShare(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("template_id")),
                UUID.fromString(row.getString("grantee_tenant_id")),
                scopes(row.getString("scopes_json")),
                row.getBoolean("enabled"),
                expiresAt == null ? null : Instant.ofEpochMilli(expiresAt),
                row.getString("created_by"),
                row.getString("approved_by"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    private static Set<PipelineTemplateShare.Scope> scopes(String json) {
        try {
            Set<PipelineTemplateShare.Scope> scopes =
                    new LinkedHashSet<>(List.of(MAPPER.readValue(json, PipelineTemplateShare.Scope[].class)));
            if (scopes.isEmpty()) {
                throw new com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException(
                        "a template share row without scopes is unreadable");
            }
            return scopes;
        } catch (JacksonException _) {
            throw new com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException(
                    "template share scopes_json is not a scope array");
        }
    }
}
