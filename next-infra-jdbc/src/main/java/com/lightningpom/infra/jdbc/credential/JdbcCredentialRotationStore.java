package com.lightningpom.infra.jdbc.credential;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialRotationStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The six credential tables as one rotation surface.
 *
 * <p>The table names are constants from the port, never caller text; {@link #replace} switches on them and
 * writes a fixed statement. All reads and writes go through the same {@link JdbcTemplate}, so the use case's
 * unit of work wraps the whole rotation in one transaction.
 */
public class JdbcCredentialRotationStore implements CredentialRotationStore {

    // Every branch names its row key `handle`: five of them are the minted id, the sixth is the variable name.
    // The tenant variables branch filters on is_secret because a plaintext row has no ciphertext and no
    // version - there is nothing for a rotation to re-seal, and a NULL key_version would otherwise read as 0.
    private static final String ROWS =
            "SELECT 'asset' AS table_name, tenant_id, id AS handle, secret_ciphertext, key_version FROM asset"
                    + " UNION ALL"
                    + " SELECT 'docker_registry', tenant_id, id, secret_ciphertext, key_version FROM docker_registry"
                    + " UNION ALL"
                    + " SELECT 'git_repository', tenant_id, id, secret_ciphertext, key_version FROM git_repository"
                    + " UNION ALL"
                    + " SELECT 'build_hook', tenant_id, config_id, secret_ciphertext, key_version FROM build_hook"
                    + " UNION ALL"
                    + " SELECT 'alert_channel', tenant_id, id, config_ciphertext, key_version FROM alert_channel"
                    + " UNION ALL"
                    + " SELECT 'tenant_variable', tenant_id, var_key, sealed_value, key_version FROM tenant_variable"
                    + " WHERE is_secret = TRUE";

    private static final String ASSET_COUNTS = "SELECT key_version, COUNT(*) AS n FROM asset GROUP BY key_version";
    private static final String REGISTRY_COUNTS =
            "SELECT key_version, COUNT(*) AS n FROM docker_registry GROUP BY key_version";
    private static final String REPOSITORY_COUNTS =
            "SELECT key_version, COUNT(*) AS n FROM git_repository GROUP BY key_version";
    private static final String HOOK_COUNTS = "SELECT key_version, COUNT(*) AS n FROM build_hook GROUP BY key_version";
    private static final String CHANNEL_COUNTS =
            "SELECT key_version, COUNT(*) AS n FROM alert_channel GROUP BY key_version";
    private static final String VARIABLE_COUNTS =
            "SELECT key_version, COUNT(*) AS n FROM tenant_variable WHERE is_secret = TRUE GROUP BY key_version";

    private static final RowMapper<int[]> COUNTS_MAPPER =
            (row, index) -> new int[] {row.getInt("key_version"), row.getInt("n")};

    private final JdbcTemplate jdbc;

    public JdbcCredentialRotationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<SecretRow> secretRows() {
        return jdbc.query(ROWS, this::map);
    }

    @Override
    public void replace(String table, TenantId tenant, String handle, String ciphertext, int keyVersion) {
        String sql = switch (table) {
            case ASSET -> "UPDATE asset SET secret_ciphertext = ?, key_version = ?" + " WHERE tenant_id = ? AND id = ?";
            case DOCKER_REGISTRY ->
                "UPDATE docker_registry SET secret_ciphertext = ?, key_version = ?" + " WHERE tenant_id = ? AND id = ?";
            case GIT_REPOSITORY ->
                "UPDATE git_repository SET secret_ciphertext = ?, key_version = ?" + " WHERE tenant_id = ? AND id = ?";
            case BUILD_HOOK ->
                "UPDATE build_hook SET secret_ciphertext = ?, key_version = ?"
                        + " WHERE tenant_id = ? AND config_id = ?";
            case ALERT_CHANNEL ->
                "UPDATE alert_channel SET config_ciphertext = ?, key_version = ?" + " WHERE tenant_id = ? AND id = ?";
            case TENANT_VARIABLE ->
                "UPDATE tenant_variable SET sealed_value = ?, key_version = ?" + " WHERE tenant_id = ? AND var_key = ?";
            default -> throw new IllegalArgumentException("unknown credential table " + table);
        };
        jdbc.update(sql, ciphertext, keyVersion, tenant.toString(), handle);
    }

    @Override
    public Map<Integer, VersionCounts> countsByVersion() {
        Map<Integer, VersionCounts> counts = new TreeMap<>();
        for (int[] row : jdbc.query(ASSET_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(row[1], 0, 0, 0, 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(REGISTRY_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, row[1], 0, 0, 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(REPOSITORY_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, row[1], 0, 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(HOOK_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, 0, row[1], 0, 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(CHANNEL_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, 0, 0, row[1], 0), JdbcCredentialRotationStore::add);
        }
        for (int[] row : jdbc.query(VARIABLE_COUNTS, COUNTS_MAPPER)) {
            counts.merge(row[0], new VersionCounts(0, 0, 0, 0, 0, row[1]), JdbcCredentialRotationStore::add);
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
                a.tenantVariable() + b.tenantVariable());
    }

    private SecretRow map(ResultSet row, int index) throws SQLException {
        return new SecretRow(
                row.getString("table_name"),
                TenantId.parse(row.getString("tenant_id")),
                row.getString("handle"),
                row.getString("secret_ciphertext"),
                row.getInt("key_version"));
    }
}
