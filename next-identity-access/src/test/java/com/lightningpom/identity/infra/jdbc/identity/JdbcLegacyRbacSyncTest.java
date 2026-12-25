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
package com.lightningpom.identity.infra.jdbc.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.LastFullRoleException;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.ScopeSpec;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRbacBootstrapStore;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRoleStore;
import com.lightningpom.identity.infra.jdbc.identity.rbac.JdbcRoleWriteStore;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class JdbcLegacyRbacSyncTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");
    private static final UUID FIRST = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID SECOND = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void leavingTheTenantClearsDynamicRolesAndRegrantDoesNotResurrectThem(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("cleanup.db"))) {
            Fixture f = new Fixture(fixture);
            f.users.save(UserAccount.local(FIRST, "first", "First", "h", AT), f.tenant, Set.of(Role.OWNER), AT);
            f.users.save(UserAccount.local(SECOND, "second", "Second", "h", AT), f.tenant, Set.of(Role.OWNER), AT);
            UUID owner = f.roleId("owner");
            RoleDefinition custom = f.roles.create(
                    f.tenant,
                    "custom",
                    "role.custom",
                    Set.of(Action.READ_BUILDS),
                    Set.of("builds"),
                    Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                    FIRST.toString(),
                    AT);
            f.roles.assignMember(f.tenant, FIRST, List.of(owner, custom.id()), AT);

            assertEquals(1, f.users.removeRolesUnlessLastOwner(FIRST, f.tenant, Set.of(Role.OWNER), AT));
            assertTrue(f.roleStore.memberRoleIds(f.tenant, FIRST).isEmpty());

            f.users.addMembership(FIRST, f.tenant, Set.of(Role.OBSERVER), AT);

            assertEquals(List.of(f.roleId("observer")), f.roleStore.memberRoleIds(f.tenant, FIRST));
        }
    }

    @Test
    void partialLegacyRevokeKeepsIndependentCustomRoles(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("partial.db"))) {
            Fixture f = new Fixture(fixture);
            f.users.save(
                    UserAccount.local(FIRST, "first", "First", "h", AT),
                    f.tenant,
                    Set.of(Role.OWNER, Role.OPERATOR),
                    AT);
            f.users.save(UserAccount.local(SECOND, "second", "Second", "h", AT), f.tenant, Set.of(Role.OWNER), AT);
            RoleDefinition custom = f.roles.create(
                    f.tenant,
                    "custom",
                    "role.custom",
                    Set.of(Action.READ_BUILDS),
                    Set.of("builds"),
                    Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                    FIRST.toString(),
                    AT);
            f.roles.assignMember(f.tenant, FIRST, List.of(f.roleId("owner"), f.roleId("operator"), custom.id()), AT);

            assertEquals(1, f.users.removeRolesUnlessLastOwner(FIRST, f.tenant, Set.of(Role.OPERATOR), AT));

            Set<UUID> remaining = Set.copyOf(f.roleStore.memberRoleIds(f.tenant, FIRST));
            assertTrue(remaining.contains(f.roleId("owner")));
            assertTrue(remaining.contains(custom.id()));
            assertFalse(remaining.contains(f.roleId("operator")));
        }
    }

    @Test
    void legacyRevokeCannotStrandTheDynamicFullRoleInvariant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invariant.db"))) {
            Fixture f = new Fixture(fixture);
            f.users.save(UserAccount.local(FIRST, "first", "First", "h", AT), f.tenant, Set.of(Role.OWNER), AT);
            f.users.save(UserAccount.local(SECOND, "second", "Second", "h", AT), f.tenant, Set.of(Role.OWNER), AT);
            f.roles.assignMember(f.tenant, SECOND, List.of(f.roleId("observer")), AT);

            assertThrows(
                    LastFullRoleException.class,
                    () -> f.users.removeRolesUnlessLastOwner(FIRST, f.tenant, Set.of(Role.OWNER), AT));

            assertEquals(Set.of(Role.OWNER), f.users.rolesOf(FIRST, f.tenant));
            assertTrue(f.roleStore.memberRoleIds(f.tenant, FIRST).contains(f.roleId("owner")));
        }
    }

    @Test
    void disablingTheLastDynamicFullRoleHolderRollsBack(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("suspend.db"))) {
            Fixture f = new Fixture(fixture);
            f.users.save(UserAccount.local(FIRST, "first", "First", "h", AT), f.tenant, Set.of(Role.OWNER), AT);
            f.users.save(UserAccount.local(SECOND, "second", "Second", "h", AT), f.tenant, Set.of(Role.OWNER), AT);
            f.roles.assignMember(f.tenant, SECOND, List.of(f.roleId("observer")), AT);

            assertThrows(LastFullRoleException.class, () -> f.users.suspendUnlessLastActiveOwner(FIRST, AT));

            assertEquals(
                    UserAccount.Status.ACTIVE,
                    f.users.findById(FIRST).orElseThrow().status());
        }
    }

    private static final class Fixture {
        private final TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
        private final JdbcUserStore users;
        private final JdbcRoleWriteStore roles;
        private final RoleStore roleStore;

        private Fixture(SqliteFixture fixture) {
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                            tenant.toString(),
                            "tenant",
                            AT.toEpochMilli());
            DataSourceTransactionManager tx = new DataSourceTransactionManager(fixture.dataSource());
            new RbacBootstrap(new JdbcRbacBootstrapStore(fixture.jdbc(), tx)).run(AT);
            users = new JdbcUserStore(fixture.jdbc(), tx);
            roles = new JdbcRoleWriteStore(fixture.jdbc(), tx);
            roleStore = new JdbcRoleStore(fixture.jdbc());
        }

        private UUID roleId(String slug) {
            return roleStore.list(tenant).stream()
                    .filter(role -> role.slug().equals(slug))
                    .findFirst()
                    .orElseThrow()
                    .id();
        }
    }
}
