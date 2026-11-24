package com.lightningpom.infra.jdbc.system;

import com.lightningpom.core.system.SystemCertificate;
import com.lightningpom.core.system.SystemCertificateStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** The platform's certificate inventory. No tenant predicate: the table has no tenant column. */
public class JdbcSystemCertificateStore implements SystemCertificateStore {

    private static final String COLUMNS = "id, name, purpose, not_before_epoch_millis, not_after_epoch_millis,"
            + " fingerprint, sealed_certificate, sealed_private_key, enabled, created_by, created_at_epoch_millis,"
            + " updated_by, updated_at_epoch_millis";

    private static final String INSERT =
            "INSERT INTO system_certificate (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String SELECT = "SELECT " + COLUMNS + " FROM system_certificate";
    private static final String DELETE = "DELETE FROM system_certificate WHERE id = ?";

    private final JdbcTemplate jdbc;

    public JdbcSystemCertificateStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<SystemCertificate> list() {
        return jdbc.query(SELECT + " ORDER BY not_after_epoch_millis, id", MAPPER);
    }

    @Override
    public Optional<SystemCertificate> find(UUID id) {
        return jdbc.query(SELECT + " WHERE id = ?", MAPPER, id.toString()).stream()
                .findFirst();
    }

    @Override
    public void create(SystemCertificate certificate) {
        jdbc.update(
                INSERT,
                certificate.id().toString(),
                certificate.name(),
                certificate.purpose(),
                certificate.notBefore().toEpochMilli(),
                certificate.notAfter().toEpochMilli(),
                certificate.fingerprint(),
                certificate.sealedCertificate(),
                certificate.sealedPrivateKey(),
                certificate.enabled(),
                certificate.createdBy(),
                certificate.createdAt().toEpochMilli(),
                certificate.updatedBy(),
                certificate.updatedAt().toEpochMilli());
    }

    @Override
    public void delete(UUID id) {
        jdbc.update(DELETE, id.toString());
    }

    private static final RowMapper<SystemCertificate> MAPPER = new RowMapper<>() {
        @Override
        public SystemCertificate mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new SystemCertificate(
                    UUID.fromString(rs.getString("id")),
                    rs.getString("name"),
                    rs.getString("purpose"),
                    Instant.ofEpochMilli(rs.getLong("not_before_epoch_millis")),
                    Instant.ofEpochMilli(rs.getLong("not_after_epoch_millis")),
                    rs.getString("fingerprint"),
                    rs.getString("sealed_certificate"),
                    rs.getString("sealed_private_key"),
                    rs.getBoolean("enabled"),
                    rs.getString("created_by"),
                    Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                    rs.getString("updated_by"),
                    Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
        }
    };
}
