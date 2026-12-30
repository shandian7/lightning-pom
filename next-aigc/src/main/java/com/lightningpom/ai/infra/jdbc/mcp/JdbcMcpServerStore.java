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
package com.lightningpom.ai.infra.jdbc.mcp;

import com.lightningpom.ai.core.mcp.McpServerStore;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

public final class JdbcMcpServerStore implements McpServerStore {

    private static final String SERVER_COLUMNS = "tenant_id,id,name,description,transport,url,"
            + "headers_ciphertext,headers_key_version,enabled,request_timeout_millis,created_by,"
            + "created_at_epoch_millis,updated_by,updated_at_epoch_millis";
    private static final String TOOL_COLUMNS = "tenant_id,server_id,id,tool_name,description,input_schema,"
            + "definition_json,definition_sha256,annotations_json,present,review_status,risk_class,"
            + "approved_definition_sha256,approved_by,approved_at_epoch_millis,last_seen_at_epoch_millis,"
            + "created_at_epoch_millis,updated_at_epoch_millis";

    private static final String INSERT_SERVER =
            "INSERT INTO mcp_server (" + SERVER_COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)";

    private static final String SELECT_SERVER =
            "SELECT " + SERVER_COLUMNS + " FROM mcp_server WHERE tenant_id = ? AND id = ?";

    private static final String UPDATE_SERVER = "UPDATE mcp_server SET name=?,description=?,url=?,"
            + "headers_ciphertext=?,headers_key_version=?,enabled=?,request_timeout_millis=?,updated_by=?,"
            + "updated_at_epoch_millis=? WHERE tenant_id=? AND id=?";

    private static final String DELETE_SERVER = "DELETE FROM mcp_server WHERE tenant_id=? AND id=?";

    private static final String SELECT_SELECTABLE = "SELECT " + SERVER_COLUMNS
            + " FROM mcp_server s WHERE tenant_id=? AND enabled=TRUE"
            + " AND EXISTS (SELECT 1 FROM mcp_server_tool t WHERE t.tenant_id=s.tenant_id"
            + " AND t.server_id=s.id AND t.present=TRUE AND t.review_status='APPROVED'"
            + " AND t.risk_class='READ_ONLY' AND t.approved_definition_sha256=t.definition_sha256)"
            + " ORDER BY name";

    private static final String INSERT_TOOL = "INSERT INTO mcp_server_tool (tenant_id,server_id,id,tool_name,"
            + "description,input_schema,definition_json,definition_sha256,annotations_json,present,"
            + "review_status,risk_class,approved_definition_sha256,approved_by,approved_at_epoch_millis,"
            + "last_seen_at_epoch_millis,created_at_epoch_millis,updated_at_epoch_millis)"
            + " VALUES (?,?,?,?,?,?,?,?,?,TRUE,'PENDING',NULL,NULL,NULL,NULL,?,?,?)";

    private static final String SELECT_TOOL =
            "SELECT " + TOOL_COLUMNS + " FROM mcp_server_tool WHERE tenant_id=? AND server_id=? AND id=?";

    private static final String LIST_TOOLS =
            "SELECT " + TOOL_COLUMNS + " FROM mcp_server_tool WHERE tenant_id=? AND server_id=? ORDER BY tool_name";

    private static final String LIST_APPROVED_TOOLS = "SELECT " + TOOL_COLUMNS
            + " FROM mcp_server_tool WHERE tenant_id=? AND server_id=? AND present=TRUE"
            + " AND review_status='APPROVED' AND risk_class='READ_ONLY'"
            + " AND approved_definition_sha256=definition_sha256 ORDER BY tool_name";

    private static final String UPDATE_TOOL_DEFINITION = "UPDATE mcp_server_tool SET description=?,"
            + "input_schema=?,definition_json=?,definition_sha256=?,annotations_json=?,present=TRUE,"
            + "review_status='PENDING',risk_class=NULL,approved_definition_sha256=NULL,approved_by=NULL,"
            + "approved_at_epoch_millis=NULL,last_seen_at_epoch_millis=?,updated_at_epoch_millis=?"
            + " WHERE tenant_id=? AND server_id=? AND id=?";

    private static final String UPDATE_TOOL_SEEN = "UPDATE mcp_server_tool SET present=TRUE,"
            + "last_seen_at_epoch_millis=?,updated_at_epoch_millis=? WHERE tenant_id=? AND server_id=? AND id=?";

    private static final String MARK_TOOL_MISSING = "UPDATE mcp_server_tool SET present=FALSE,"
            + "updated_at_epoch_millis=? WHERE tenant_id=? AND server_id=? AND id=?";

    private static final String UPDATE_TOOL_REVIEW = "UPDATE mcp_server_tool SET review_status=?,risk_class=?,"
            + "approved_definition_sha256=?,approved_by=?,approved_at_epoch_millis=?,updated_at_epoch_millis=?"
            + " WHERE tenant_id=? AND server_id=? AND id=?";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcMcpServerStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public PageResult<McpServer> pageServers(TenantId tenant, PageRequest request, String query, Boolean enabled) {
        StringBuilder where = new StringBuilder("tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        if (query != null && !query.isBlank()) {
            where.append(" AND LOWER(name) LIKE ?");
            args.add("%" + query.trim().toLowerCase(Locale.ROOT) + "%");
        }
        if (enabled != null) {
            where.append(" AND enabled = ?");
            args.add(enabled);
        }
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*) FROM mcp_server WHERE " + where,
                "SELECT " + SERVER_COLUMNS + " FROM mcp_server WHERE " + where
                        + " ORDER BY updated_at_epoch_millis DESC, name ASC LIMIT ? OFFSET ?",
                SERVER_MAPPER,
                request,
                args);
    }

    @Override
    public Optional<McpServer> findServer(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_SERVER, SERVER_MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public void createServer(McpServer server) {
        jdbc.update(INSERT_SERVER, serverArgs(server));
    }

    @Override
    public boolean updateServer(McpServer server) {
        return jdbc.update(
                        UPDATE_SERVER,
                        server.name(),
                        server.description(),
                        server.url(),
                        ciphertext(server.headersSecret()),
                        version(server.headersSecret()),
                        server.enabled(),
                        server.requestTimeoutMillis(),
                        server.updatedBy(),
                        server.updatedAt().toEpochMilli(),
                        server.tenant().toString(),
                        server.id().toString())
                > 0;
    }

    @Override
    public boolean deleteServer(TenantId tenant, UUID id) {
        return jdbc.update(DELETE_SERVER, tenant.toString(), id.toString()) > 0;
    }

    @Override
    public PageResult<McpServerTool> pageTools(
            TenantId tenant,
            UUID serverId,
            PageRequest request,
            McpServerTool.ReviewStatus reviewStatus,
            Boolean present) {
        StringBuilder where = new StringBuilder("tenant_id = ? AND server_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.add(serverId.toString());
        if (reviewStatus != null) {
            where.append(" AND review_status = ?");
            args.add(reviewStatus.name());
        }
        if (present != null) {
            where.append(" AND present = ?");
            args.add(present);
        }
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*) FROM mcp_server_tool WHERE " + where,
                "SELECT " + TOOL_COLUMNS + " FROM mcp_server_tool WHERE " + where
                        + " ORDER BY tool_name LIMIT ? OFFSET ?",
                TOOL_MAPPER,
                request,
                args);
    }

    @Override
    public Optional<McpServerTool> findTool(TenantId tenant, UUID serverId, UUID toolId) {
        return jdbc.query(SELECT_TOOL, TOOL_MAPPER, tenant.toString(), serverId.toString(), toolId.toString()).stream()
                .findFirst();
    }

    @Override
    public List<McpServerTool> listTools(TenantId tenant, UUID serverId, boolean approvedOnly) {
        return jdbc.query(
                approvedOnly ? LIST_APPROVED_TOOLS : LIST_TOOLS, TOOL_MAPPER, tenant.toString(), serverId.toString());
    }

    @Override
    public SyncCounts replaceDiscoveredTools(
            TenantId tenant, UUID serverId, List<DiscoveredTool> discovered, Instant now) {
        return transactions.execute(status -> synchronizeDiscoveredTools(tenant, serverId, discovered, now));
    }

    private SyncCounts synchronizeDiscoveredTools(
            TenantId tenant, UUID serverId, List<DiscoveredTool> discovered, Instant now) {
        List<McpServerTool> existing = listTools(tenant, serverId, false);
        Map<String, McpServerTool> byName = indexToolsByName(existing);
        Set<String> seen = new HashSet<>();
        int added = 0;
        int changed = 0;
        long millis = now.toEpochMilli();
        for (DiscoveredTool tool : discovered) {
            if (!seen.add(tool.name())) {
                throw new IllegalArgumentException("duplicate remote tool name " + tool.name());
            }
            McpServerTool old = byName.get(tool.name());
            if (old == null) {
                insertDiscoveredTool(tenant, serverId, tool, millis);
                added++;
            } else if (!old.definitionSha256().equals(tool.definitionSha256())) {
                refreshToolDefinition(tenant, serverId, old, tool, millis);
                changed++;
            } else {
                markToolSeen(tenant, serverId, old, millis);
            }
        }
        int missing = markToolsMissing(tenant, serverId, existing, seen, millis);
        return new SyncCounts(added, changed, missing, discovered.size());
    }

    private static Map<String, McpServerTool> indexToolsByName(List<McpServerTool> tools) {
        var byName = new java.util.HashMap<String, McpServerTool>();
        tools.forEach(tool -> byName.put(tool.name(), tool));
        return byName;
    }

    private void insertDiscoveredTool(TenantId tenant, UUID serverId, DiscoveredTool tool, long millis) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                INSERT_TOOL,
                tenant.toString(),
                serverId.toString(),
                id.toString(),
                tool.name(),
                tool.description(),
                tool.inputSchemaJson(),
                tool.definitionJson(),
                tool.definitionSha256(),
                tool.annotationsJson(),
                millis,
                millis,
                millis);
    }

    private void refreshToolDefinition(
            TenantId tenant, UUID serverId, McpServerTool old, DiscoveredTool tool, long millis) {
        jdbc.update(
                UPDATE_TOOL_DEFINITION,
                tool.description(),
                tool.inputSchemaJson(),
                tool.definitionJson(),
                tool.definitionSha256(),
                tool.annotationsJson(),
                millis,
                millis,
                tenant.toString(),
                serverId.toString(),
                old.id().toString());
    }

    private void markToolSeen(TenantId tenant, UUID serverId, McpServerTool old, long millis) {
        jdbc.update(
                UPDATE_TOOL_SEEN,
                millis,
                millis,
                tenant.toString(),
                serverId.toString(),
                old.id().toString());
    }

    private int markToolsMissing(
            TenantId tenant, UUID serverId, List<McpServerTool> existing, Set<String> seen, long millis) {
        int missing = 0;
        for (McpServerTool old : existing) {
            if (!seen.contains(old.name()) && old.present()) {
                jdbc.update(
                        MARK_TOOL_MISSING,
                        millis,
                        tenant.toString(),
                        serverId.toString(),
                        old.id().toString());
                missing++;
            }
        }
        return missing;
    }

    @Override
    public boolean reviewTool(
            TenantId tenant,
            UUID serverId,
            UUID toolId,
            McpServerTool.ReviewStatus status,
            McpServerTool.RiskClass riskClass,
            String approvedDefinitionSha256,
            String approvedBy,
            Instant approvedAt,
            Instant now) {
        return jdbc.update(
                        UPDATE_TOOL_REVIEW,
                        status.name(),
                        riskClass == null ? null : riskClass.name(),
                        approvedDefinitionSha256,
                        approvedBy,
                        approvedAt == null ? null : approvedAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenant.toString(),
                        serverId.toString(),
                        toolId.toString())
                > 0;
    }

    @Override
    public List<McpServer> listSelectable(TenantId tenant) {
        return jdbc.query(SELECT_SELECTABLE, SERVER_MAPPER, tenant.toString());
    }

    private Object[] serverArgs(McpServer s) {
        List<Object> args = new ArrayList<>();
        args.add(s.tenant().toString());
        args.add(s.id().toString());
        args.add(s.name());
        args.add(s.description());
        args.add(s.transport());
        args.add(s.url());
        args.add(ciphertext(s.headersSecret()));
        args.add(version(s.headersSecret()));
        args.add(s.enabled());
        args.add(s.requestTimeoutMillis());
        args.add(s.createdBy());
        args.add(s.createdAt().toEpochMilli());
        args.add(s.updatedBy());
        args.add(s.updatedAt().toEpochMilli());
        return args.toArray();
    }

    private static String ciphertext(SealedSecret secret) {
        return secret == null ? null : secret.ciphertext();
    }

    private static Integer version(SealedSecret secret) {
        return secret == null ? null : secret.keyVersion();
    }

    private static Integer integer(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        return value == null ? null : ((Number) value).intValue();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static final RowMapper<McpServer> SERVER_MAPPER = (rs, n) -> new McpServer(
            new TenantId(UUID.fromString(rs.getString("tenant_id"))),
            UUID.fromString(rs.getString("id")),
            rs.getString("name"),
            rs.getString("description"),
            rs.getString("transport"),
            rs.getString("url"),
            rs.getString("headers_ciphertext") == null
                    ? null
                    : new SealedSecret(rs.getString("headers_ciphertext"), integer(rs, "headers_key_version")),
            integer(rs, "headers_key_version"),
            rs.getBoolean("enabled"),
            rs.getInt("request_timeout_millis"),
            rs.getString("created_by"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
            rs.getString("updated_by"),
            Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));

    private static final RowMapper<McpServerTool> TOOL_MAPPER = (rs, n) -> new McpServerTool(
            new TenantId(UUID.fromString(rs.getString("tenant_id"))),
            UUID.fromString(rs.getString("server_id")),
            UUID.fromString(rs.getString("id")),
            rs.getString("tool_name"),
            rs.getString("description"),
            rs.getString("input_schema"),
            rs.getString("definition_json"),
            rs.getString("definition_sha256"),
            rs.getString("annotations_json"),
            rs.getBoolean("present"),
            McpServerTool.ReviewStatus.valueOf(rs.getString("review_status")),
            rs.getString("risk_class") == null ? null : McpServerTool.RiskClass.valueOf(rs.getString("risk_class")),
            rs.getString("approved_definition_sha256"),
            rs.getString("approved_by"),
            instant(rs, "approved_at_epoch_millis"),
            instant(rs, "last_seen_at_epoch_millis"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
            Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
}
