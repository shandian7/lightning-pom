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
package com.lightningpom.identity.infra.jdbc.identity.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class JdbcRbacBootstrapStoreTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void oneBootCreatesTheThreeRolesAndBackfillsMembership(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rbac.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seedTenant(fixture, tenant, "user-owner", "OWNER");
            seedTenant(fixture, tenant, "user-reader", "OBSERVER");

            JdbcRbacBootstrapStore store =
                    new JdbcRbacBootstrapStore(fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource()));
            RbacBootstrap bootstrap = new RbacBootstrap(store);
            bootstrap.run(AT);

            assertEquals(3, count(fixture, "SELECT COUNT(*) FROM tenant_role WHERE tenant_id = ?", tenant.toString()));
            assertEquals(
                    62,
                    count(
                            fixture,
                            "SELECT COUNT(*) FROM tenant_role_action a JOIN tenant_role r"
                                    + " ON r.tenant_id = a.tenant_id AND r.id = a.role_id"
                                    + " WHERE a.tenant_id = ? AND r.slug = 'owner'",
                            tenant));
            assertEquals(
                    10,
                    count(
                            fixture,
                            "SELECT COUNT(*) FROM tenant_role_action a JOIN tenant_role r"
                                    + " ON r.tenant_id = a.tenant_id AND r.id = a.role_id"
                                    + " WHERE a.tenant_id = ? AND r.slug = 'observer'",
                            tenant));
            assertEquals(
                    42,
                    count(fixture, "SELECT COUNT(*) FROM tenant_role_scope WHERE tenant_id = ?", tenant.toString()));
            assertEquals(2, count(fixture, "SELECT COUNT(*) FROM member_role WHERE tenant_id = ?", tenant.toString()));
            assertEquals(
                    13,
                    count(
                            fixture,
                            "SELECT COUNT(*) FROM tenant_role_menu WHERE tenant_id = ? AND role_id IN"
                                    + " (SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = 'observer')",
                            tenant.toString(),
                            tenant.toString()));
            assertEquals(
                    47,
                    count(
                            fixture,
                            "SELECT COUNT(*) FROM tenant_role_menu WHERE tenant_id = ? AND role_id IN"
                                    + " (SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = 'owner')",
                            tenant.toString(),
                            tenant.toString()));

            bootstrap.run(AT.plusSeconds(60));
            assertEquals(3, count(fixture, "SELECT COUNT(*) FROM tenant_role WHERE tenant_id = ?", tenant.toString()));
            assertEquals(2, count(fixture, "SELECT COUNT(*) FROM member_role WHERE tenant_id = ?", tenant));
        }
    }

    @Test
    void aNonUniqueFailureDuringBootstrapIsNotSwallowed(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rbac-constraint.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seedTenant(fixture, tenant, "user-owner", "OWNER");
            fixture.jdbc()
                    .execute("CREATE TRIGGER reject_role BEFORE INSERT ON tenant_role BEGIN"
                            + " SELECT RAISE(ABORT, 'CHECK constraint failed: reject_role'); END");
            JdbcRbacBootstrapStore store =
                    new JdbcRbacBootstrapStore(fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource()));

            assertThrows(DataAccessException.class, () -> new RbacBootstrap(store).run(AT));
        }
    }

    private static void seedTenant(SqliteFixture fixture, TenantId tenant, String userId, String role) {
        fixture.jdbc()
                .update(
                        "INSERT OR IGNORE INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                        tenant.toString(),
                        "tenant-" + tenant,
                        AT.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT OR IGNORE INTO app_user (id, login_name, display_name, identity_source, status,"
                                + " created_at_epoch_millis) VALUES (?, ?, ?, 'LOCAL', 'ACTIVE', ?)",
                        userId,
                        userId,
                        userId,
                        AT.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT OR IGNORE INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                                + " VALUES (?, ?, ?, ?)",
                        userId,
                        tenant.toString(),
                        role,
                        AT.toEpochMilli());
    }

    private static int count(SqliteFixture fixture, String sql, Object... args) {
        return fixture.jdbc().queryForObject(sql, Integer.class, args);
    }
}
