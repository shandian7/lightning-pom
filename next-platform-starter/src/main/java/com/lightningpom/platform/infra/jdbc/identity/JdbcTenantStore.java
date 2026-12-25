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
package com.lightningpom.platform.infra.jdbc.identity;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantAlreadyExistsException;
import com.lightningpom.core.identity.TenantDisplayNameTakenException;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStatusUnavailableException;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.TenantVisibility;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The V1 {@code tenant} table, which has had rows in it since the first migration and no way to be written
 * until a deployment needed more than one of them.
 */
public class JdbcTenantStore implements TenantStore {

    private static final String INSERT =
            "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)";

    private static final String SELECT_NAME = "SELECT display_name FROM tenant WHERE id = ?";
    private static final String SELECT_ALL = "SELECT t.id, t.display_name, COALESCE(s.status, 'ACTIVE') AS status,"
            + " COALESCE(t.visibility, 'PUBLIC') AS visibility, t.created_at_epoch_millis"
            + " FROM tenant t LEFT JOIN tenant_status s ON s.tenant_id = t.id"
            + " ORDER BY t.display_name, t.id";
    private static final String SELECT_STATUS =
            "SELECT COALESCE((SELECT status FROM tenant_status WHERE tenant_id = ?), 'ACTIVE')";
    private static final String SELECT_VISIBILITY = "SELECT COALESCE(visibility, 'PUBLIC') FROM tenant WHERE id = ?";
    private static final String INSERT_STATUS = "INSERT INTO tenant_status (tenant_id, status, changed_at_epoch_millis)"
            + " SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM tenant_status WHERE tenant_id = ?)";
    private static final String UPDATE_STATUS =
            "UPDATE tenant_status SET status = ?, changed_at_epoch_millis = ? WHERE tenant_id = ?";
    private static final String UPDATE_VISIBILITY = "UPDATE tenant SET visibility = ? WHERE id = ?";

    private final JdbcTemplate jdbc;

    public JdbcTenantStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(TenantId tenant, String displayName, Instant at) {
        try {
            jdbc.update(INSERT, tenant.toString(), displayName, at.toEpochMilli());
        } catch (DataAccessException taken) {
            if (ConstraintViolations.isUniqueViolationOnTenantId(taken)) {
                throw new TenantAlreadyExistsException(tenant);
            }
            if (ConstraintViolations.isUniqueViolationOnTenantDisplayName(taken)) {
                throw new TenantDisplayNameTakenException(displayName);
            }
            throw taken;
        }
    }

    @Override
    public Optional<String> displayNameOf(TenantId tenant) {
        return jdbc.query(SELECT_NAME, (row, number) -> row.getString("display_name"), tenant.toString()).stream()
                .findFirst();
    }

    @Override
    public List<TenantRecord> listAll() {
        return jdbc.query(
                SELECT_ALL,
                (row, number) -> new TenantRecord(
                        TenantId.parse(row.getString("id")),
                        row.getString("display_name"),
                        TenantStatus.valueOf(row.getString("status")),
                        TenantVisibility.valueOf(row.getString("visibility")),
                        Instant.ofEpochMilli(row.getLong("created_at_epoch_millis"))));
    }

    @Override
    public TenantStatus statusOf(TenantId tenant) {
        try {
            return jdbc
                    .query(SELECT_STATUS, (row, number) -> TenantStatus.valueOf(row.getString(1)), tenant.toString())
                    .stream()
                    .findFirst()
                    .orElse(TenantStatus.ACTIVE);
        } catch (DataAccessException unavailable) {
            throw new TenantStatusUnavailableException("cannot read status for tenant " + tenant, unavailable);
        }
    }

    @Override
    public Optional<TenantVisibility> visibilityOf(TenantId tenant) {
        List<TenantVisibility> found = jdbc.query(
                SELECT_VISIBILITY, (row, number) -> TenantVisibility.valueOf(row.getString(1)), tenant.toString());
        return found.stream().findFirst();
    }

    @Override
    public void setStatus(TenantId tenant, TenantStatus status) {
        if (displayNameOf(tenant).isEmpty()) {
            throw new IllegalArgumentException("no tenant " + tenant + " is registered");
        }
        long now = Instant.now().toEpochMilli();
        jdbc.update(INSERT_STATUS, tenant.toString(), status.name(), now, tenant.toString());
        jdbc.update(UPDATE_STATUS, status.name(), now, tenant.toString());
    }

    @Override
    public void setVisibility(TenantId tenant, TenantVisibility visibility) {
        if (displayNameOf(tenant).isEmpty()) {
            throw new IllegalArgumentException("no tenant " + tenant + " is registered");
        }
        jdbc.update(UPDATE_VISIBILITY, visibility.name(), tenant.toString());
    }
}
