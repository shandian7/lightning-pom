package com.lightningpom.infra.jdbc.identity;

import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The TOTP registration row, keyed by account id.
 *
 * <p>Every statement is a named constant because {@code TenantScopeInventoryTest} accounts for the unscoped
 * statements by name: the table is global like {@code app_user}, and a literal handed straight to the driver
 * would make that account incomplete without anything going red.
 *
 * <p>The two upsert spellings are the project's only vendor-gated pair, for the same reason as the audit chain
 * head: MySQL and SQLite disagree on the syntax, and every other word of the statement is identical.
 */
public class JdbcMfaStore implements MfaStore {

    private static final String SELECT =
            "SELECT secret_ciphertext, confirmed_at_epoch_millis, last_used_step FROM app_user_mfa WHERE user_id = ?";

    private static final String SAVE_PENDING_MYSQL = "INSERT INTO app_user_mfa (user_id, secret_ciphertext,"
            + " confirmed_at_epoch_millis, last_used_step, created_at_epoch_millis, updated_at_epoch_millis)"
            + " VALUES (?, ?, NULL, 0, ?, ?) ON DUPLICATE KEY UPDATE secret_ciphertext = VALUES(secret_ciphertext),"
            + " confirmed_at_epoch_millis = NULL, last_used_step = 0, updated_at_epoch_millis ="
            + " VALUES(updated_at_epoch_millis)";

    private static final String SAVE_PENDING_SQLITE = "INSERT INTO app_user_mfa (user_id, secret_ciphertext,"
            + " confirmed_at_epoch_millis, last_used_step, created_at_epoch_millis, updated_at_epoch_millis)"
            + " VALUES (?, ?, NULL, 0, ?, ?) ON CONFLICT (user_id) DO UPDATE SET"
            + " secret_ciphertext = excluded.secret_ciphertext, confirmed_at_epoch_millis = NULL,"
            + " last_used_step = 0, updated_at_epoch_millis = excluded.updated_at_epoch_millis";

    private static final String CONFIRM = "UPDATE app_user_mfa SET confirmed_at_epoch_millis = ?,"
            + " last_used_step = ?, updated_at_epoch_millis = ?"
            + " WHERE user_id = ? AND confirmed_at_epoch_millis IS NULL";

    private static final String CONSUME_STEP = "UPDATE app_user_mfa SET last_used_step = ?,"
            + " updated_at_epoch_millis = ?" + " WHERE user_id = ? AND last_used_step < ?";

    private static final String DELETE = "DELETE FROM app_user_mfa WHERE user_id = ?";

    private final JdbcTemplate jdbc;
    private final String savePending;

    public JdbcMfaStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.savePending = switch (vendor) {
            case MYSQL -> SAVE_PENDING_MYSQL;
            case SQLITE -> SAVE_PENDING_SQLITE;
        };
    }

    @Override
    public Optional<MfaRecord> find(UUID userId) {
        return jdbc.query(SELECT, MAPPER, userId.toString()).stream().findFirst();
    }

    @Override
    public void savePending(UUID userId, String ciphertext, Instant at) {
        jdbc.update(savePending, userId.toString(), ciphertext, at.toEpochMilli(), at.toEpochMilli());
    }

    @Override
    public boolean confirm(UUID userId, long step, Instant at) {
        return jdbc.update(CONFIRM, at.toEpochMilli(), step, at.toEpochMilli(), userId.toString()) > 0;
    }

    @Override
    public boolean consumeStep(UUID userId, long step, Instant at) {
        return jdbc.update(CONSUME_STEP, step, at.toEpochMilli(), userId.toString(), step) > 0;
    }

    @Override
    public boolean delete(UUID userId) {
        return jdbc.update(DELETE, userId.toString()) > 0;
    }

    private static final RowMapper<MfaRecord> MAPPER = new RowMapper<>() {
        @Override
        public MfaRecord mapRow(ResultSet resultSet, int rowNum) throws SQLException {
            long confirmed = resultSet.getLong("confirmed_at_epoch_millis");
            Instant confirmedAt = resultSet.wasNull() ? null : Instant.ofEpochMilli(confirmed);
            return new MfaRecord(
                    resultSet.getString("secret_ciphertext"), confirmedAt, resultSet.getLong("last_used_step"));
        }
    };
}
