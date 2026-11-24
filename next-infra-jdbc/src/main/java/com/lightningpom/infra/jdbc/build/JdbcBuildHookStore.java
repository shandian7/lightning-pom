package com.lightningpom.infra.jdbc.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.BuildHookStore;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The hook rows. One per configuration, replaced in place; the dialect difference between an upsert and a
 * merge is kept out of the schema by an update-then-insert pair, with the insert's unique violation retried
 * as the update it raced.
 */
public class JdbcBuildHookStore implements BuildHookStore {

    private static final String SELECT = "SELECT secret_ciphertext, key_version, updated_at_epoch_millis, updated_by"
            + " FROM build_hook WHERE tenant_id = ? AND config_id = ?";

    private static final String UPDATE = "UPDATE build_hook SET secret_ciphertext = ?, key_version = ?,"
            + " updated_at_epoch_millis = ?, updated_by = ? WHERE tenant_id = ? AND config_id = ?";

    private static final String INSERT = "INSERT INTO build_hook"
            + " (tenant_id, config_id, secret_ciphertext, key_version, updated_at_epoch_millis, updated_by)"
            + " VALUES (?, ?, ?, ?, ?, ?)";

    private static final String DELETE = "DELETE FROM build_hook WHERE tenant_id = ? AND config_id = ?";

    private final JdbcTemplate jdbc;

    public JdbcBuildHookStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<BuildHook> find(TenantId tenant, UUID configId) {
        return jdbc
                .query(
                        SELECT,
                        (rs, rowNum) -> new BuildHook(
                                tenant,
                                configId,
                                new SealedSecret(rs.getString("secret_ciphertext"), rs.getInt("key_version")),
                                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")),
                                rs.getString("updated_by")),
                        tenant.toString(),
                        configId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public void save(BuildHook hook) {
        int changed = jdbc.update(
                UPDATE,
                hook.secret().ciphertext(),
                hook.secret().keyVersion(),
                hook.updatedAt().toEpochMilli(),
                hook.updatedBy(),
                hook.tenant().toString(),
                hook.configId().toString());
        if (changed > 0) {
            return;
        }
        try {
            jdbc.update(
                    INSERT,
                    hook.tenant().toString(),
                    hook.configId().toString(),
                    hook.secret().ciphertext(),
                    hook.secret().keyVersion(),
                    hook.updatedAt().toEpochMilli(),
                    hook.updatedBy());
        } catch (DuplicateKeyException raced) {
            // Two setters on one configuration: the loser's row is the same fact written twice, and the last
            // write wins exactly as it would have if the update had found the row.
            jdbc.update(
                    UPDATE,
                    hook.secret().ciphertext(),
                    hook.secret().keyVersion(),
                    hook.updatedAt().toEpochMilli(),
                    hook.updatedBy(),
                    hook.tenant().toString(),
                    hook.configId().toString());
        }
    }

    @Override
    public boolean delete(TenantId tenant, UUID configId) {
        return jdbc.update(DELETE, tenant.toString(), configId.toString()) > 0;
    }
}
