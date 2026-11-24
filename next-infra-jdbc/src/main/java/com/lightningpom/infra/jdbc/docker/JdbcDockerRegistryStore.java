package com.lightningpom.infra.jdbc.docker;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.docker.DockerRegistryTakenException;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.infra.jdbc.ConstraintViolations;
import com.lightningpom.infra.jdbc.PagedQuery;
import com.lightningpom.infra.jdbc.ScopeSql;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The registry rows. The secret is the envelope the cipher produced; this adapter never sees a plaintext
 * credential and never writes one.
 */
public class JdbcDockerRegistryStore implements DockerRegistryStore {

    private static final String COLUMNS =
            "tenant_id, id, host, username, secret_ciphertext, key_version," + " created_by, created_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO docker_registry (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ALL =
            "SELECT " + COLUMNS + " FROM docker_registry WHERE tenant_id = ? ORDER BY host";

    @Override
    public PageResult<DockerRegistry> page(TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        ScopeSql scoped = ScopeSql.of(scope, callerId, "id", "created_by");
        String predicate = " FROM docker_registry WHERE tenant_id = ? AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + COLUMNS + predicate + " ORDER BY host LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM docker_registry WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_BY_HOST =
            "SELECT " + COLUMNS + " FROM docker_registry WHERE tenant_id = ? AND host = ?";

    private static final String DELETE = "DELETE FROM docker_registry WHERE tenant_id = ? AND id = ?";

    private final JdbcTemplate jdbc;

    public JdbcDockerRegistryStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<DockerRegistry> list(TenantId tenant) {
        return jdbc.query(SELECT_ALL, MAPPER, tenant.toString());
    }

    @Override
    public Optional<DockerRegistry> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<DockerRegistry> findByHost(TenantId tenant, String host) {
        return jdbc.query(SELECT_BY_HOST, MAPPER, tenant.toString(), host).stream()
                .findFirst();
    }

    @Override
    public void create(DockerRegistry registry) {
        try {
            jdbc.update(
                    INSERT,
                    registry.tenant().toString(),
                    registry.id().toString(),
                    registry.host(),
                    registry.username(),
                    registry.secret().ciphertext(),
                    registry.secret().keyVersion(),
                    registry.createdBy(),
                    registry.createdAt().toEpochMilli());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolationOnHost(e)) {
                throw new DockerRegistryTakenException(
                        "a registry for host " + registry.host() + " already exists in this tenant");
            }
            throw e;
        }
    }

    @Override
    public boolean delete(TenantId tenant, UUID id) {
        return jdbc.update(DELETE, tenant.toString(), id.toString()) > 0;
    }

    private static final RowMapper<DockerRegistry> MAPPER = new RowMapper<>() {
        @Override
        public DockerRegistry mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new DockerRegistry(
                    UUID.fromString(rs.getString("id")),
                    TenantId.parse(rs.getString("tenant_id")),
                    rs.getString("host"),
                    rs.getString("username"),
                    new SealedSecret(rs.getString("secret_ciphertext"), rs.getInt("key_version")),
                    rs.getString("created_by"),
                    Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")));
        }
    };
}
