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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.identity.rbac.JdbcPermissionResolver;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class JdbcPermissionResolverTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void anOwnerSeesTheBuiltInActionsMenusAndTenantScopes(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("permissions.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant, "owner-1");
            bootstrap(fixture).run(AT);
            // The cache rents pairs the dynamic-RBAC marker governs; the bootstrap builds role templates,
            // not this row.
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                                    + " VALUES (?, ?, ?)",
                            tenant.toString(),
                            "owner-1",
                            AT.toEpochMilli());

            PermissionSnapshot snapshot = resolver(fixture).resolve(tenant, "owner-1");
            assertTrue(snapshot.allows(Action.MANAGE_MEMBERSHIP));
            assertEquals(62, snapshot.actions().size());
            assertEquals(47, snapshot.menus().size() + snapshot.buttons().size());
            assertEquals(14, snapshot.scopes().size());
            assertEquals(1, snapshot.roles().size());
            assertEquals("owner", snapshot.roles().getFirst().slug());
            assertFalse(snapshot.platformAdmin());
            assertTrue(snapshot.scopeOf(ResourceType.AGENT).tenantWide());
        }
    }

    @Test
    void selfAndCustomAreTheUnionOfTheRolesRows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("permissions.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant, "owner-1");
            bootstrap(fixture).run(AT);
            // The cache rents pairs the dynamic-RBAC marker governs; the bootstrap builds role templates,
            // not this row.
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                                    + " VALUES (?, ?, ?)",
                            tenant.toString(),
                            "owner-1",
                            AT.toEpochMilli());
            UUID role = UUID.fromString(fixture.jdbc()
                    .queryForObject(
                            "SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = 'owner'",
                            String.class,
                            tenant.toString()));
            fixture.jdbc()
                    .update(
                            "DELETE FROM tenant_role_scope WHERE tenant_id = ? AND role_id = ? AND resource_type = 'AGENT'",
                            tenant.toString(),
                            role.toString());
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_role_scope (tenant_id, role_id, resource_type, kind) VALUES (?, ?, 'AGENT', 'SELF')",
                            tenant.toString(),
                            role.toString());
            UUID second = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_role (id, tenant_id, template_id, slug, name_key, builtin, version,"
                                    + " created_at_epoch_millis, created_by) VALUES (?, ?, NULL, 'custom', 'role.custom', 0, 0, ?, 'test')",
                            second.toString(),
                            tenant.toString(),
                            AT.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO member_role (tenant_id, user_id, role_id, created_at_epoch_millis)"
                                    + " VALUES (?, 'owner-1', ?, ?)",
                            tenant.toString(),
                            second.toString(),
                            AT.toEpochMilli());
            UUID custom = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_role_scope (tenant_id, role_id, resource_type, kind) VALUES (?, ?, 'AGENT', 'CUSTOM')",
                            tenant.toString(),
                            second.toString());
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_role_scope_resource (tenant_id, role_id, resource_type, resource_id)"
                                    + " VALUES (?, ?, 'AGENT', ?)",
                            tenant.toString(),
                            second.toString(),
                            custom.toString());

            ResolvedScope scope = resolver(fixture).resolve(tenant, "owner-1").scopeOf(ResourceType.AGENT);
            assertTrue(scope.self());
            assertEquals(Set.of(custom), scope.ids());
        }
    }

    @Test
    void aUserWithoutMembershipHasAnEmptySnapshotAndPlatformAdminIsSeparate(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("permissions.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            PermissionSnapshot empty = resolver(fixture).resolve(tenant, "nobody");
            assertTrue(empty.actions().isEmpty());
            assertTrue(empty.scopes().isEmpty());
            assertFalse(empty.platformAdmin());

            fixture.jdbc()
                    .update(
                            "INSERT INTO platform_admin (user_id, created_at_epoch_millis) VALUES (?, ?)",
                            "nobody",
                            AT.toEpochMilli());
            assertTrue(resolver(fixture).resolve(tenant, "nobody").platformAdmin());
        }
    }

    @Test
    void aVersionBumpMakesTheNextResolveSeeTheChange(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("permissions-version.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant, "owner-1");
            bootstrap(fixture).run(AT);
            // The cache rents pairs the dynamic-RBAC marker governs; the bootstrap builds role templates,
            // not this row.
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                                    + " VALUES (?, ?, ?)",
                            tenant.toString(),
                            "owner-1",
                            AT.toEpochMilli());

            JdbcPermissionResolver resolver = resolver(fixture);
            assertTrue(resolver.resolve(tenant, "owner-1").allows(Action.MANAGE_MEMBERSHIP));

            // The role write's own bump, then the change it announced - both before the next read.
            fixture.jdbc()
                    .update(
                            "UPDATE tenant_member_rbac SET version = version + 1 WHERE tenant_id = ? AND user_id = ?",
                            tenant.toString(),
                            "owner-1");
            fixture.jdbc()
                    .update(
                            "DELETE FROM member_role WHERE tenant_id = ? AND user_id = ?",
                            tenant.toString(),
                            "owner-1");

            PermissionSnapshot after = resolver.resolve(tenant, "owner-1");
            assertFalse(after.allows(Action.MANAGE_MEMBERSHIP), "a bumped version must invalidate the cached copy");
            assertEquals(0, after.roles().size());
        }
    }

    @Test
    void anUnchangedVersionIsServedFromTheCache(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("permissions-hit.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant, "owner-1");
            bootstrap(fixture).run(AT);
            // The cache rents pairs the dynamic-RBAC marker governs; the bootstrap builds role templates,
            // not this row.
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                                    + " VALUES (?, ?, ?)",
                            tenant.toString(),
                            "owner-1",
                            AT.toEpochMilli());

            JdbcPermissionResolver resolver = resolver(fixture);
            PermissionSnapshot first = resolver.resolve(tenant, "owner-1");
            // The rows change without a version bump - exactly the window the cache rents; the served copy is
            // still the one stamped with the version that was current.
            fixture.jdbc()
                    .update(
                            "DELETE FROM member_role WHERE tenant_id = ? AND user_id = ?",
                            tenant.toString(),
                            "owner-1");

            PermissionSnapshot second = resolver.resolve(tenant, "owner-1");
            assertSame(first, second, "same version must return the cached instance");
            assertTrue(second.allows(Action.MANAGE_MEMBERSHIP));
        }
    }

    private static JdbcPermissionResolver resolver(SqliteFixture fixture) {
        return new JdbcPermissionResolver(fixture.jdbc());
    }

    private static RbacBootstrap bootstrap(SqliteFixture fixture) {
        return new RbacBootstrap(
                new JdbcRbacBootstrapStore(fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource())));
    }

    private static void seed(SqliteFixture fixture, TenantId tenant, String user) {
        fixture.jdbc()
                .update(
                        "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                        tenant.toString(),
                        "tenant",
                        AT.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT INTO app_user (id, login_name, display_name, identity_source, status, created_at_epoch_millis)"
                                + " VALUES (?, ?, ?, 'LOCAL', 'ACTIVE', ?)",
                        user,
                        user,
                        user,
                        AT.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis) VALUES (?, ?, 'OWNER', ?)",
                        user,
                        tenant.toString(),
                        AT.toEpochMilli());
    }
}
