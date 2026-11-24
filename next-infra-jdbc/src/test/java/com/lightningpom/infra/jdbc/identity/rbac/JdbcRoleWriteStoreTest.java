package com.lightningpom.infra.jdbc.identity.rbac;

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
import com.lightningpom.core.usecase.RbacBootstrap;
import com.lightningpom.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
