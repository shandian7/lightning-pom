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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.LastPlatformAdminException;
import com.lightningpom.core.security.PlatformAdminAlreadyExistsException;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.rbac.JdbcPlatformAdminStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcPlatformAdminStoreTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void grantListCountAndRevoke(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("admins.db"))) {
            UUID user = UUID.randomUUID();
            seedUser(fixture, user);
            JdbcPlatformAdminStore store = new JdbcPlatformAdminStore(fixture.jdbc());

            assertFalse(store.exists(user));
            store.grant(user, "bootstrap", AT);
            assertTrue(store.exists(user));
            assertEquals(1, store.count());
            assertEquals(List.of(user), store.list());
            assertThrows(PlatformAdminAlreadyExistsException.class, () -> store.grant(user, "bootstrap", AT));

            assertThrows(LastPlatformAdminException.class, () -> store.revokeUnlessLast(user));
            UUID second = UUID.randomUUID();
            seedUser(fixture, second);
            store.grant(second, "bootstrap", AT);
            store.revokeUnlessLast(user);
            assertFalse(store.exists(user));
            assertTrue(store.exists(second));
            assertThrows(LastPlatformAdminException.class, () -> store.revokeUnlessLast(second));
        }
    }

    @Test
    void grantingAnUnknownAccountIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("admins.db"))) {
            assertThrows(
                    PlatformAdminUserNotFoundException.class,
                    () -> new JdbcPlatformAdminStore(fixture.jdbc()).grant(UUID.randomUUID(), "bootstrap", AT));
        }
    }

    @Test
    void theVersionBumpsForEveryTenantPairOfThePerson(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("admins-version.db"))) {
            UUID user = UUID.randomUUID();
            seedUser(fixture, user);
            TenantId first = TenantId.parse(UUID.randomUUID().toString());
            TenantId second = TenantId.parse(UUID.randomUUID().toString());
            for (TenantId tenant : List.of(first, second)) {
                fixture.jdbc()
                        .update(
                                "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                                        + " VALUES (?, ?, ?)",
                                tenant.toString(),
                                user.toString(),
                                AT.toEpochMilli());
            }
            JdbcPlatformAdminStore store = new JdbcPlatformAdminStore(fixture.jdbc());

            store.bumpPermissionVersion(user);
            assertEquals(
                    1L,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT version FROM tenant_member_rbac WHERE tenant_id = ?",
                                    Long.class,
                                    first.toString()));
            assertEquals(
                    1L,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT version FROM tenant_member_rbac WHERE tenant_id = ?",
                                    Long.class,
                                    second.toString()));

            store.bumpPermissionVersion(user);
            assertEquals(
                    2L,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT version FROM tenant_member_rbac WHERE tenant_id = ?",
                                    Long.class,
                                    first.toString()));
        }
    }

    private static void seedUser(SqliteFixture fixture, UUID id) {
        fixture.jdbc()
                .update(
                        "INSERT INTO app_user (id, login_name, display_name, identity_source, status, created_at_epoch_millis)"
                                + " VALUES (?, ?, ?, 'LOCAL', 'ACTIVE', ?)",
                        id.toString(),
                        "admin-" + id,
                        "admin",
                        AT.toEpochMilli());
    }
}
