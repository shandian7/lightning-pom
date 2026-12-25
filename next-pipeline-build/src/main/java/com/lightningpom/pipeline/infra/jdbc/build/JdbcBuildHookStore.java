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
package com.lightningpom.pipeline.infra.jdbc.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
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

    private static final String INSERT_REQUEST = "INSERT INTO build_hook_request"
            + " (tenant_id, config_id, idempotency_key, timestamp_epoch_millis, body_sha256,"
            + " created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?)";

    private static final String DELETE_REQUEST =
            "DELETE FROM build_hook_request WHERE tenant_id = ? AND config_id = ? AND idempotency_key = ?";

    private static final String CLEANUP_REQUESTS = "DELETE FROM build_hook_request WHERE created_at_epoch_millis < ?";

    private final JdbcTemplate jdbc;

    public JdbcBuildHookStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<BuildHook> find(TenantId tenant, UUID configId) {
        return jdbc
                .query(
                        SELECT,
                        (rs, _) -> new BuildHook(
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
        } catch (DuplicateKeyException _) {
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

    @Override
    public boolean reserveRequest(
            TenantId tenant,
            UUID configId,
            String idempotencyKey,
            long timestampSeconds,
            String bodySha256,
            Instant now) {
        try {
            jdbc.update(
                    INSERT_REQUEST,
                    tenant.toString(),
                    configId.toString(),
                    idempotencyKey,
                    timestampSeconds * 1_000,
                    bodySha256,
                    now.toEpochMilli());
            return true;
        } catch (DataAccessException duplicate) {
            // The same delivery presented twice: the primary key refused the second row, which is the
            // answer - this caller did not claim it. Recognised through ConstraintViolations because SQLite
            // reports this as an uncategorized failure rather than Spring's DuplicateKeyException.
            if (ConstraintViolations.isUniqueViolation(duplicate)) {
                return false;
            }
            throw duplicate;
        }
    }

    @Override
    public void releaseRequest(TenantId tenant, UUID configId, String idempotencyKey) {
        jdbc.update(DELETE_REQUEST, tenant.toString(), configId.toString(), idempotencyKey);
    }

    @Override
    public int cleanupRequests(Instant before) {
        return jdbc.update(CLEANUP_REQUESTS, before.toEpochMilli());
    }
}
