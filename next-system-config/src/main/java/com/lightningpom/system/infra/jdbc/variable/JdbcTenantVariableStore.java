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
package com.lightningpom.system.infra.jdbc.variable;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.core.variable.TenantVariableStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The tenant variable set on both engines.
 *
 * <p>{@link #save} writes the row as an insert and falls back to an update only when the unique key says the name
 * already exists. That keeps one statement per dialect - this adapter deliberately has no vendor switch, because
 * {@code DatabaseVendor} documents exactly two places where the engines legitimately differ and an upsert is not
 * one of them. The race between two writers is settled by the same unique key: the loser's insert fails, and its
 * update then writes the value it meant to write.
 *
 * <p>{@code is_secret} is read as a boolean; both engines store it as the integer their BOOLEAN maps to, and the
 * driver converts.
 */
public class JdbcTenantVariableStore implements TenantVariableStore {

    private static final String COLUMNS = "tenant_id, var_key, plain_value, sealed_value, key_version, is_secret,"
            + " created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by";

    private static final String INSERT =
            "INSERT INTO tenant_variable (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE = "UPDATE tenant_variable SET plain_value = ?, sealed_value = ?,"
            + " key_version = ?, is_secret = ?, updated_at_epoch_millis = ?, updated_by = ?"
            + " WHERE tenant_id = ? AND var_key = ?";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM tenant_variable WHERE tenant_id = ? AND var_key = ?";

    private static final String PAGE_PREDICATE = " FROM tenant_variable WHERE tenant_id = ?";

    private static final String ORDERED = " ORDER BY var_key";

    private static final String SELECT_ALL = "SELECT " + COLUMNS + PAGE_PREDICATE + ORDERED;

    private static final String DELETE = "DELETE FROM tenant_variable WHERE tenant_id = ? AND var_key = ?";

    private static final RowMapper<TenantVariable> MAPPER = JdbcTenantVariableStore::map;

    private final JdbcTemplate jdbc;

    public JdbcTenantVariableStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public PageResult<TenantVariable> page(TenantId tenant, PageRequest request) {
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + PAGE_PREDICATE,
                "SELECT " + COLUMNS + PAGE_PREDICATE + ORDERED + " LIMIT ? OFFSET ?",
                MAPPER,
                request,
                List.of(tenant.toString()));
    }

    @Override
    public List<TenantVariable> listAll(TenantId tenant) {
        return jdbc.query(SELECT_ALL, MAPPER, tenant.toString());
    }

    @Override
    public Optional<TenantVariable> find(TenantId tenant, String key) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), key).stream().findFirst();
    }

    @Override
    public void save(TenantVariable variable) {
        try {
            jdbc.update(
                    INSERT,
                    variable.tenant().toString(),
                    variable.key(),
                    variable.plainValue(),
                    variable.sealed() == null ? null : variable.sealed().ciphertext(),
                    variable.sealed() == null ? null : variable.sealed().keyVersion(),
                    variable.isSecret(),
                    variable.createdAt().toEpochMilli(),
                    variable.createdBy(),
                    variable.updatedAt().toEpochMilli(),
                    variable.updatedBy());
        } catch (DataAccessException e) {
            if (!ConstraintViolations.isUniqueViolation(e)) {
                throw e;
            }
            jdbc.update(
                    UPDATE,
                    variable.plainValue(),
                    variable.sealed() == null ? null : variable.sealed().ciphertext(),
                    variable.sealed() == null ? null : variable.sealed().keyVersion(),
                    variable.isSecret(),
                    variable.updatedAt().toEpochMilli(),
                    variable.updatedBy(),
                    variable.tenant().toString(),
                    variable.key());
        }
    }

    @Override
    public boolean delete(TenantId tenant, String key) {
        return jdbc.update(DELETE, tenant.toString(), key) > 0;
    }

    private static TenantVariable map(ResultSet rs, int row) throws SQLException {
        int keyVersion = rs.getInt("key_version");
        Integer version = rs.wasNull() ? null : keyVersion;
        String sealed = rs.getString("sealed_value");
        return new TenantVariable(
                TenantId.parse(rs.getString("tenant_id")),
                rs.getString("var_key"),
                rs.getString("plain_value"),
                sealed == null ? null : new SealedSecret(sealed, version == null ? 0 : version),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")),
                rs.getString("updated_by"));
    }
}
