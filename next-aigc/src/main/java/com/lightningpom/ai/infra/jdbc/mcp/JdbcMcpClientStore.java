package com.lightningpom.ai.infra.jdbc.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.mcp.McpClient;
import com.lightningpom.core.mcp.McpClientStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** The registered MCP clients. The token is write-only: the row keeps a hash and a sealed copy, never plaintext. */
public class JdbcMcpClientStore implements McpClientStore {

    private static final String COLUMNS =
            "tenant_id, id, client_id, name, role, token_prefix, token_sha256, token_ciphertext,"
                    + " token_key_version, created_by, created_at_epoch_millis, revoked_at_epoch_millis,"
                    + " last_used_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO mcp_client (" + COLUMNS + ")" + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM mcp_client WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_BY_CLIENT =
            "SELECT " + COLUMNS + " FROM mcp_client WHERE tenant_id = ? AND client_id = ?";

    private static final String REVOKE =
            "UPDATE mcp_client SET revoked_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND revoked_at_epoch_millis IS NULL";

    private static final String TOUCH =
            "UPDATE mcp_client SET last_used_at_epoch_millis = ? WHERE tenant_id = ? AND client_id = ?"
                    + " AND (last_used_at_epoch_millis IS NULL OR last_used_at_epoch_millis < ?)";

    private final JdbcTemplate jdbc;

    public JdbcMcpClientStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public PageResult<McpClient> page(TenantId tenant, PageRequest request) {
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*) FROM mcp_client WHERE tenant_id = ?",
                "SELECT " + COLUMNS + " FROM mcp_client WHERE tenant_id = ? ORDER BY created_at_epoch_millis DESC"
                        + " LIMIT ? OFFSET ?",
                MAPPER,
                request,
                List.of(tenant.toString()));
    }

    @Override
    public Optional<McpClient> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<McpClient> findByClientId(TenantId tenant, String clientId) {
        return jdbc.query(SELECT_BY_CLIENT, MAPPER, tenant.toString(), clientId).stream()
                .findFirst();
    }

    @Override
    public void create(McpClient client) {
        jdbc.update(
                INSERT,
                client.tenant().toString(),
                client.id().toString(),
                client.clientId(),
                client.name(),
                client.role().name(),
                client.tokenPrefix(),
                client.tokenSha256(),
                client.tokenSecret().ciphertext(),
                client.tokenSecret().keyVersion(),
                client.createdBy(),
                client.createdAt().toEpochMilli(),
                client.revokedAt() == null ? null : client.revokedAt().toEpochMilli(),
                client.lastUsedAt() == null ? null : client.lastUsedAt().toEpochMilli());
    }

    @Override
    public boolean revoke(TenantId tenant, UUID id, Instant revokedAt) {
        return jdbc.update(REVOKE, revokedAt.toEpochMilli(), tenant.toString(), id.toString()) > 0;
    }

    @Override
    public void touch(TenantId tenant, String clientId, Instant now) {
        jdbc.update(
                TOUCH,
                now.toEpochMilli(),
                tenant.toString(),
                clientId,
                now.minusSeconds(60).toEpochMilli());
    }

    private static final RowMapper<McpClient> MAPPER = (rs, rowNum) -> new McpClient(
            new TenantId(UUID.fromString(rs.getString("tenant_id"))),
            UUID.fromString(rs.getString("id")),
            rs.getString("client_id"),
            rs.getString("name"),
            Role.valueOf(rs.getString("role")),
            rs.getString("token_prefix"),
            rs.getString("token_sha256"),
            new SealedSecret(rs.getString("token_ciphertext"), rs.getInt("token_key_version")),
            rs.getString("created_by"),
            Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
            instant(rs, "revoked_at_epoch_millis"),
            instant(rs, "last_used_at_epoch_millis"));

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
