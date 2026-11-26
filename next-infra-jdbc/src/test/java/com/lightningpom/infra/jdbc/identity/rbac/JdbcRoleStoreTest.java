package com.lightningpom.infra.jdbc.identity.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.ScopeKind;
import com.lightningpom.core.usecase.RbacBootstrap;
import com.lightningpom.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class JdbcRoleStoreTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void theThreeBuiltInRolesComeBackFullyConfigured(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("roles.db"))) {
            TenantId tenant = TenantId.parse(UUID.randomUUID().toString());
            seed(fixture, tenant);
            new RbacBootstrap(new JdbcRbacBootstrapStore(
                            fixture.jdbc(), new DataSourceTransactionManager(fixture.dataSource())))
                    .run(AT);

            List<RoleDefinition> roles = new JdbcRoleStore(fixture.jdbc()).list(tenant);
            assertEquals(
                    List.of("observer", "operator", "owner"),
                    roles.stream().map(RoleDefinition::slug).toList());

            RoleDefinition owner = roles.get(2);
            // 47 actions and 40 menus: the rollback opened its own action (T275), the tenant variables
            // carries it is visible to every role holding it, the console's object split moved the pages, and
            // V118 added the pipeline page and nine buttons behind the three pipeline actions.
            assertEquals(47, owner.actions().size());
            assertTrue(owner.actions().contains(Action.MANAGE_MEMBERSHIP));
            assertEquals(40, owner.menus().size());
            assertEquals(14, owner.scopes().size());
            assertEquals(
                    ScopeKind.TENANT, owner.scopes().get(ResourceType.AGENT).kind());
            assertEquals(0, owner.version());
            assertTrue(owner.builtin());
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
                                + " VALUES ('owner-1', 'owner-1', 'owner-1', 'LOCAL', 'ACTIVE', ?)",
                        AT.toEpochMilli());
        fixture.jdbc()
                .update(
                        "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis) VALUES ('owner-1', ?, 'OWNER', ?)",
                        tenant.toString(),
                        AT.toEpochMilli());
    }
}
