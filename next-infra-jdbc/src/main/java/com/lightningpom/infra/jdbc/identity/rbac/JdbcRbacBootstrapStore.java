package com.lightningpom.infra.jdbc.identity.rbac;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.RbacBootstrapStore;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleSeed;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** JDBC half of RoleBootstrap. Every write is insert-if-absent, because a first boot may be interrupted. */
public class JdbcRbacBootstrapStore implements RbacBootstrapStore {

    private static final String TENANT_IDS =
            "SELECT DISTINCT tenant_id FROM app_membership UNION SELECT id FROM tenant";

    private static final String INSERT_ROLE =
            "INSERT INTO tenant_role (id, tenant_id, template_id, slug, name_key, builtin, version,"
                    + " created_at_epoch_millis, created_by)"
                    + " SELECT ?, ?, ?, ?, ?, ?, 0, ?, ? WHERE NOT EXISTS ("
                    + "SELECT 1 FROM tenant_role WHERE tenant_id = ? AND slug = ?)";

    private static final String SELECT_ROLE = "SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = ?";

    private static final String INSERT_ACTION =
            "INSERT INTO tenant_role_action (tenant_id, role_id, action) SELECT ?, ?, ? WHERE NOT EXISTS ("
                    + "SELECT 1 FROM tenant_role_action WHERE tenant_id = ? AND role_id = ? AND action = ?)";

    private static final String INSERT_MENU =
            "INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code) SELECT ?, ?, ? WHERE NOT EXISTS ("
                    + "SELECT 1 FROM tenant_role_menu WHERE tenant_id = ? AND role_id = ? AND menu_code = ?)";

    private static final String INSERT_SCOPE =
            "INSERT INTO tenant_role_scope (tenant_id, role_id, resource_type, kind) SELECT ?, ?, ?, 'TENANT' WHERE NOT EXISTS ("
                    + "SELECT 1 FROM tenant_role_scope WHERE tenant_id = ? AND role_id = ? AND resource_type = ?)";

    private static final String INSERT_LOCK =
            "INSERT INTO tenant_rbac_lock (tenant_id, version) SELECT ?, 0 WHERE NOT EXISTS ("
                    + "SELECT 1 FROM tenant_rbac_lock WHERE tenant_id = ?)";

    private static final String BACKFILL_MEMBERS =
            "INSERT INTO member_role (tenant_id, user_id, role_id, created_at_epoch_millis)"
                    + " SELECT m.tenant_id, m.user_id, r.id, m.created_at_epoch_millis"
                    + " FROM app_membership m JOIN tenant_role r"
                    + " ON r.tenant_id = m.tenant_id AND r.slug = LOWER(m.role)"
                    + " WHERE m.tenant_id = ? AND NOT EXISTS ("
                    + "SELECT 1 FROM member_role x WHERE x.tenant_id = m.tenant_id)"
                    + " AND NOT EXISTS (SELECT 1 FROM tenant_member_rbac b"
                    + " WHERE b.tenant_id = m.tenant_id AND b.user_id = m.user_id)";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public JdbcRbacBootstrapStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public List<TenantId> tenantIds() {
        Set<TenantId> out = new LinkedHashSet<>();
        for (String id : jdbc.queryForList(TENANT_IDS, String.class)) {
            if (id != null && !id.isBlank()) {
                out.add(TenantId.parse(id));
            }
        }
        return new ArrayList<>(out);
    }

    @Override
    public void initializeTenant(TenantId tenant, List<RoleSeed> roles, Instant now) {
        transaction.executeWithoutResult(status -> {
            insertIgnore(INSERT_LOCK, tenant.toString(), tenant.toString());
            for (RoleSeed role : roles) {
                UUID roleId = ensureRole(tenant, role, now);
                for (var action : role.actions()) {
                    insertIgnore(
                            INSERT_ACTION,
                            tenant.toString(),
                            roleId.toString(),
                            action.name(),
                            tenant.toString(),
                            roleId.toString(),
                            action.name());
                }
                for (String menu : role.menus()) {
                    insertIgnore(
                            INSERT_MENU,
                            tenant.toString(),
                            roleId.toString(),
                            menu,
                            tenant.toString(),
                            roleId.toString(),
                            menu);
                }
                for (ResourceType type : role.tenantScopedResources()) {
                    insertIgnore(
                            INSERT_SCOPE,
                            tenant.toString(),
                            roleId.toString(),
                            type.name(),
                            tenant.toString(),
                            roleId.toString(),
                            type.name());
                }
            }
            jdbc.update(BACKFILL_MEMBERS, tenant.toString());
        });
    }

    private UUID ensureRole(TenantId tenant, RoleSeed role, Instant now) {
        String existing =
                jdbc.query(SELECT_ROLE, (rs, rowNum) -> rs.getString(1), tenant.toString(), role.slug()).stream()
                        .findFirst()
                        .orElse(null);
        if (existing != null) {
            return UUID.fromString(existing);
        }
        UUID id = UUID.randomUUID();
        insertIgnore(
                INSERT_ROLE,
                id.toString(),
                tenant.toString(),
                role.templateId().toString(),
                role.slug(),
                role.nameKey(),
                true,
                now.toEpochMilli(),
                "rbac-bootstrap",
                tenant.toString(),
                role.slug());
        return UUID.fromString(jdbc.queryForObject(SELECT_ROLE, String.class, tenant.toString(), role.slug()));
    }

    private void insertIgnore(String sql, Object... args) {
        try {
            jdbc.update(sql, args);
        } catch (DuplicateKeyException | UncategorizedSQLException raced) {
            // Another instance or a previous interrupted boot already wrote this row. SQLite reports the
            // primary-key refusal as an uncategorized engine error rather than Spring's duplicate-key type.
        }
    }
}
