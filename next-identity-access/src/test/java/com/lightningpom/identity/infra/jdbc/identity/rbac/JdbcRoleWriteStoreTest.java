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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.LastFullRoleException;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBuiltinException;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleSlugTakenException;
import com.lightningpom.core.security.RoleVersionConflictException;
import com.lightningpom.core.security.ScopeSpec;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.identity.FullRoleInvariant;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class JdbcRoleWriteStoreTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void createUpdateDeleteRespectTheLockAndTheLastFullRole(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("writes.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant);
            new RbacBootstrap(new JdbcRbacBootstrapStore(
                            fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource())))
                    .run(AT);
            JdbcRoleWriteStore store =
                    new JdbcRoleWriteStore(fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource()));

            RoleDefinition created = store.create(
                    tenant,
                    "release",
                    "role.release",
                    Set.of(Action.READ_BUILDS),
                    Set.of("builds"),
                    Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                    "owner-1",
                    AT);
            assertEquals("release", created.slug());
            assertEquals(0, created.version());

            RoleDefinition updated = store.update(
                    tenant,
                    created.id(),
                    0,
                    "role.release-v2",
                    Set.of(Action.READ_BUILDS, Action.MANAGE_BUILDS),
                    Set.of("builds", "me"),
                    Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                    "owner-1",
                    AT);
            assertEquals(1, updated.version());
            assertThrows(
                    RoleVersionConflictException.class,
                    () -> store.update(
                            tenant,
                            created.id(),
                            0,
                            "stale",
                            Set.of(Action.READ_BUILDS),
                            Set.of("builds"),
                            Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                            "owner-1",
                            AT));

            UUID builtinOwner = UUID.fromString(fixture.jdbc()
                    .queryForObject(
                            "SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = 'owner'",
                            String.class,
                            tenant.toString()));
            assertThrows(RoleBuiltinException.class, () -> store.delete(tenant, builtinOwner));
            store.delete(tenant, created.id());
            assertEquals(3, new JdbcRoleStore(fixture.jdbc()).list(tenant).size());
        }
    }

    @Test
    void aDuplicateSlugAndAMemberWriteThatWouldStrandTheTenantAreRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("writes.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant);
            new RbacBootstrap(new JdbcRbacBootstrapStore(
                            fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource())))
                    .run(AT);
            JdbcRoleWriteStore store =
                    new JdbcRoleWriteStore(fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource()));

            store.create(
                    tenant,
                    "release",
                    "role.release",
                    Set.of(Action.READ_BUILDS),
                    Set.of("builds"),
                    Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                    "owner-1",
                    AT);
            assertThrows(
                    RoleSlugTakenException.class,
                    () -> store.create(
                            tenant,
                            "release",
                            "role.release-2",
                            Set.of(Action.READ_BUILDS),
                            Set.of("builds"),
                            Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                            "owner-1",
                            AT));

            UUID observer = UUID.fromString(fixture.jdbc()
                    .queryForObject(
                            "SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = 'observer'",
                            String.class,
                            tenant.toString()));
            assertThrows(
                    LastFullRoleException.class,
                    () -> store.assignMember(
                            tenant, UUID.fromString("00000000-0000-0000-0000-000000000001"), List.of(observer), AT));
        }
    }

    @Test
    void duplicateRoleIdsAreOneSetWrite(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("duplicate-roles.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant);
            new RbacBootstrap(new JdbcRbacBootstrapStore(
                            fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource())))
                    .run(AT);
            fixture.jdbc()
                    .update(
                            "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                                    + " VALUES (?, ?, 'OBSERVER', ?)",
                            "00000000-0000-0000-0000-000000000002",
                            tenant.toString(),
                            AT.toEpochMilli());
            JdbcRoleWriteStore store =
                    new JdbcRoleWriteStore(fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource()));
            UUID observer = UUID.fromString(fixture.jdbc()
                    .queryForObject(
                            "SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = 'observer'",
                            String.class,
                            tenant.toString()));

            store.assignMember(
                    tenant, UUID.fromString("00000000-0000-0000-0000-000000000002"), List.of(observer, observer), AT);

            assertEquals(
                    1,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM member_role WHERE tenant_id = ? AND user_id = ?",
                                    Integer.class,
                                    tenant.toString(),
                                    "00000000-0000-0000-0000-000000000002"));
        }
    }

    @Test
    void disabledOrFormerMembersDoNotCountAsFullRoleHolders(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("holders.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant);
            new RbacBootstrap(new JdbcRbacBootstrapStore(
                            fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource())))
                    .run(AT);
            FullRoleInvariant invariant = new FullRoleInvariant(fixture.jdbc());
            invariant.assertFullRoleHolder(tenant);

            fixture.jdbc()
                    .update(
                            "UPDATE app_user SET status = 'DISABLED' WHERE id = '00000000-0000-0000-0000-000000000001'");
            assertThrows(LastFullRoleException.class, () -> invariant.assertFullRoleHolder(tenant));

            fixture.jdbc()
                    .update("UPDATE app_user SET status = 'ACTIVE' WHERE id = '00000000-0000-0000-0000-000000000001'");
            fixture.jdbc()
                    .update(
                            "DELETE FROM app_membership WHERE tenant_id = ? AND user_id = '00000000-0000-0000-0000-000000000001'",
                            tenant.toString());
            assertThrows(LastFullRoleException.class, () -> invariant.assertFullRoleHolder(tenant));
        }
    }

    @Test
    void aNonUniqueDatabaseFailureIsNotReportedAsATakenSlug(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("constraint.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant);
            new RbacBootstrap(new JdbcRbacBootstrapStore(
                            fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource())))
                    .run(AT);
            fixture.jdbc()
                    .execute("CREATE TRIGGER reject_role BEFORE INSERT ON tenant_role BEGIN"
                            + " SELECT RAISE(ABORT, 'CHECK constraint failed: reject_role'); END");
            JdbcRoleWriteStore store =
                    new JdbcRoleWriteStore(fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource()));

            assertThrows(
                    DataAccessException.class,
                    () -> store.create(
                            tenant,
                            "blocked",
                            "role.blocked",
                            Set.of(Action.READ_BUILDS),
                            Set.of("builds"),
                            Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                            "owner-1",
                            AT));
        }
    }

    @Test
    void aRoleWriteBumpsThePairVersion(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("role-version.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant);
            UUID member = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                                    + " VALUES (?, ?, ?)",
                            tenant.toString(),
                            member.toString(),
                            AT.toEpochMilli());
            JdbcRoleWriteStore store =
                    new JdbcRoleWriteStore(fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource()));

            store.bumpPermissionVersion(tenant, member);
            assertEquals(
                    1L,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT version FROM tenant_member_rbac WHERE tenant_id = ? AND user_id = ?",
                                    Long.class,
                                    tenant.toString(),
                                    member.toString()));
            // A pair with no marker row is nothing to invalidate; the write is a no-op, not an error.
            store.bumpPermissionVersion(tenant, UUID.randomUUID());
            assertEquals(
                    1L,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT version FROM tenant_member_rbac WHERE tenant_id = ? AND user_id = ?",
                                    Long.class,
                                    tenant.toString(),
                                    member.toString()));
        }
    }

    private static void seed(SqliteFixture fixture, TenantId tenant) {
        fixture.jdbc()
                .update(
                        "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                        tenant.toString(),
                        "tenant",
                        AT.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT INTO app_user (id, login_name, display_name, identity_source, status, created_at_epoch_millis)"
                                + " VALUES ('00000000-0000-0000-0000-000000000001', 'owner', 'owner', 'LOCAL', 'ACTIVE', ?)",
                        AT.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT INTO app_user (id, login_name, display_name, identity_source, status, created_at_epoch_millis)"
                                + " VALUES ('00000000-0000-0000-0000-000000000002', 'other', 'other', 'LOCAL', 'ACTIVE', ?)",
                        AT.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                                + " VALUES ('00000000-0000-0000-0000-000000000001', ?, 'OWNER', ?)",
                        tenant.toString(),
                        AT.toEpochMilli());
    }
}
