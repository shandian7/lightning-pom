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
package com.lightningpom.identity.infra.jdbc.credential;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialRotationStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The credential tables as one rotation surface.
 *
 * <p>The table names are constants from the port, never caller text; {@link #replace} switches on them and
 * writes a fixed statement. All reads and writes go through the same {@link JdbcTemplate}, so the use case's
 * unit of work wraps the whole rotation in one transaction.
 *
 * <p>Each table is queried separately. A cross-table UNION would have to agree on the type of the version
 * column in all three dialects, but {@code pipeline_trigger.secret_key_version} is VARCHAR while every other
 * version column is an integer; PostgreSQL rejects the mixed UNION before a row is ever read. Reading one
 * table at a time also lets GIT and SVN repository rows be selected from their own mutually exclusive columns.
 */
public class JdbcCredentialRotationStore implements CredentialRotationStore {

    // Every statement projects the same four columns: table_name, tenant_id, handle and the two secret
    // columns under the common names secret_ciphertext / key_version. Only sealed rows are in scope: a
    // plaintext tenant variable or a non-HOOK trigger has no envelope to re-seal, and a NULL version would
    // otherwise read as zero.
    private static final String ASSET_ROWS =
            "SELECT 'asset' AS table_name, tenant_id, id AS handle, secret_ciphertext, key_version FROM asset";
    private static final String REGISTRY_ROWS =
            "SELECT 'docker_registry' AS table_name, tenant_id, id AS handle, secret_ciphertext, key_version"
                    + " FROM docker_registry";
    private static final String GIT_ROWS =
            "SELECT 'git_repository' AS table_name, tenant_id, id AS handle, secret_ciphertext, key_version"
                    + " FROM git_repository WHERE kind = 'GIT'";
    private static final String SVN_ROWS = "SELECT 'git_repository_svn' AS table_name, tenant_id, id AS handle,"
            + " svn_secret_ciphertext AS secret_ciphertext, svn_key_version AS key_version"
            + " FROM git_repository WHERE kind = 'SVN'";
    private static final String HOOK_ROWS =
            "SELECT 'build_hook' AS table_name, tenant_id, config_id AS handle, secret_ciphertext, key_version"
                    + " FROM build_hook";
    private static final String CHANNEL_ROWS =
            "SELECT 'alert_channel' AS table_name, tenant_id, id AS handle, config_ciphertext AS secret_ciphertext,"
                    + " key_version FROM alert_channel";
    private static final String VARIABLE_ROWS =
            "SELECT 'tenant_variable' AS table_name, tenant_id, var_key AS handle, sealed_value AS secret_ciphertext,"
                    + " key_version FROM tenant_variable WHERE is_secret = TRUE";
    private static final String PIPELINE_TRIGGER_ROWS =
            "SELECT 'pipeline_trigger' AS table_name, tenant_id, id AS handle, secret_ciphertext,"
                    + " secret_key_version AS key_version FROM pipeline_trigger"
                    + " WHERE kind = 'HOOK' AND secret_ciphertext IS NOT NULL";

    private static final String MCP_SERVER_ROWS =
            "SELECT 'mcp_server' AS table_name, tenant_id, id AS handle, headers_ciphertext AS secret_ciphertext,"
                    + " headers_key_version AS key_version FROM mcp_server WHERE headers_ciphertext IS NOT NULL";

    private static final String[] ROW_QUERIES = {
        ASSET_ROWS,
        REGISTRY_ROWS,
        GIT_ROWS,
        SVN_ROWS,
        HOOK_ROWS,
        CHANNEL_ROWS,
        VARIABLE_ROWS,
        PIPELINE_TRIGGER_ROWS,
        MCP_SERVER_ROWS
    };

    // The single guard row, bumped rather than read: an UPDATE takes the row's write lock in every dialect,
    // which is the point - the value itself is never used. Running it inside the use case's unit of work means
    // the lock spans the whole rotation, not just this statement.
    private static final String LOCK_GUARD = "UPDATE credential_rotation_guard SET version = version + 1 WHERE id = 1";

    private static final String ASSET_COUNTS = "SELECT key_version, COUNT(*) AS n FROM asset GROUP BY key_version";
    private static final String REGISTRY_COUNTS =
            "SELECT key_version, COUNT(*) AS n FROM docker_registry GROUP BY key_version";
    private static final String GIT_COUNTS =
            "SELECT key_version, COUNT(*) AS n FROM git_repository WHERE kind = 'GIT' GROUP BY key_version";
    private static final String SVN_COUNTS =
            "SELECT svn_key_version AS key_version, COUNT(*) AS n FROM git_repository WHERE kind = 'SVN'"
                    + " GROUP BY svn_key_version";
    private static final String HOOK_COUNTS = "SELECT key_version, COUNT(*) AS n FROM build_hook GROUP BY key_version";
    private static final String CHANNEL_COUNTS =
            "SELECT key_version, COUNT(*) AS n FROM alert_channel GROUP BY key_version";
    private static final String VARIABLE_COUNTS =
            "SELECT key_version, COUNT(*) AS n FROM tenant_variable WHERE is_secret = TRUE GROUP BY key_version";
    private static final String PIPELINE_TRIGGER_COUNTS =
            "SELECT secret_key_version AS key_version, COUNT(*) AS n FROM pipeline_trigger WHERE kind = 'HOOK'"
                    + " AND secret_ciphertext IS NOT NULL GROUP BY secret_key_version";

    private static final String MCP_SERVER_COUNTS =
            "SELECT headers_key_version AS key_version, COUNT(*) AS n FROM mcp_server"
                    + " WHERE headers_ciphertext IS NOT NULL GROUP BY headers_key_version";

    private static final RowMapper<int[]> COUNTS_MAPPER =
            (row, index) -> new int[] {version(row, "key_version"), row.getInt("n")};

    private final JdbcTemplate jdbc;

    public JdbcCredentialRotationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void lock() {
        if (jdbc.update(LOCK_GUARD) == 0) {
            throw new IllegalStateException("credential rotation guard row is missing");
        }
    }

    @Override
    public List<SecretRow> secretRows() {
        List<SecretRow> rows = new ArrayList<>();
        for (String sql : ROW_QUERIES) {
            rows.addAll(jdbc.query(sql, this::map));
        }
        return rows;
    }

    @Override
    public void replace(String table, TenantId tenant, String handle, String ciphertext, int keyVersion) {
        String sql = switch (table) {
            case ASSET -> "UPDATE asset SET secret_ciphertext = ?, key_version = ?" + " WHERE tenant_id = ? AND id = ?";
            case DOCKER_REGISTRY ->
                "UPDATE docker_registry SET secret_ciphertext = ?, key_version = ?" + " WHERE tenant_id = ? AND id = ?";
            case GIT_REPOSITORY ->
                "UPDATE git_repository SET secret_ciphertext = ?, key_version = ?"
                        + " WHERE tenant_id = ? AND id = ? AND kind = 'GIT'";
            case GIT_REPOSITORY_SVN ->
                "UPDATE git_repository SET svn_secret_ciphertext = ?, svn_key_version = ?"
                        + " WHERE tenant_id = ? AND id = ? AND kind = 'SVN'";
            case BUILD_HOOK ->
                "UPDATE build_hook SET secret_ciphertext = ?, key_version = ?"
                        + " WHERE tenant_id = ? AND config_id = ?";
            case ALERT_CHANNEL ->
                "UPDATE alert_channel SET config_ciphertext = ?, key_version = ?" + " WHERE tenant_id = ? AND id = ?";
            case TENANT_VARIABLE ->
                "UPDATE tenant_variable SET sealed_value = ?, key_version = ?" + " WHERE tenant_id = ? AND var_key = ?";
            case PIPELINE_TRIGGER ->
                "UPDATE pipeline_trigger SET secret_ciphertext = ?, secret_key_version = ?"
                        + " WHERE tenant_id = ? AND id = ? AND kind = 'HOOK'";
            case MCP_SERVER ->
                "UPDATE mcp_server SET headers_ciphertext = ?, headers_key_version = ?"
                        + " WHERE tenant_id = ? AND id = ?";
            default -> throw new IllegalArgumentException("unknown credential table " + table);
        };
        jdbc.update(sql, ciphertext, keyVersion, tenant.toString(), handle);
    }

    @Override
    public Map<Integer, VersionCounts> countsByVersion() {
        Map<Integer, VersionCounts> counts = new TreeMap<>();
        for (int[] row : jdbc.query(ASSET_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(row[1], 0, 0, 0, 0, 0, 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(REGISTRY_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, row[1], 0, 0, 0, 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(GIT_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, row[1], 0, 0, 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(SVN_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, row[1], 0, 0, 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(HOOK_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, 0, row[1], 0, 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(CHANNEL_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, 0, 0, row[1], 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(VARIABLE_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, 0, 0, 0, row[1], 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(PIPELINE_TRIGGER_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, 0, 0, 0, 0, row[1], 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(MCP_SERVER_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, 0, 0, 0, 0, 0, row[1]), JdbcCredentialRotationStore::add);
        }
        return counts;
    }

    private static VersionCounts add(VersionCounts a, VersionCounts b) {
        return new VersionCounts(
                a.asset() + b.asset(),
                a.dockerRegistry() + b.dockerRegistry(),
                a.gitRepository() + b.gitRepository(),
                a.buildHook() + b.buildHook(),
                a.alertChannel() + b.alertChannel(),
                a.tenantVariable() + b.tenantVariable(),
                a.pipelineTrigger() + b.pipelineTrigger(),
                a.mcpServer() + b.mcpServer());
    }

    private SecretRow map(ResultSet row, int index) throws SQLException {
        return new SecretRow(
                row.getString("table_name"),
                TenantId.parse(row.getString("tenant_id")),
                row.getString("handle"),
                row.getString("secret_ciphertext"),
                version(row, "key_version"));
    }

    /** The pipeline trigger version is stored as VARCHAR; the other tables store integers. */
    private static int version(ResultSet row, String column) throws SQLException {
        String raw = row.getString(column);
        if (raw == null) {
            throw new IllegalStateException("a credential row has no " + column);
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException malformed) {
            throw new IllegalStateException("a credential row has a malformed " + column + ": " + raw, malformed);
        }
    }
}
