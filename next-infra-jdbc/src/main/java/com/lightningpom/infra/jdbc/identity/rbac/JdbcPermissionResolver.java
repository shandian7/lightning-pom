package com.lightningpom.infra.jdbc.identity.rbac;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleRef;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** JDBC half of PermissionResolver. Every query is scoped by the caller's tenant and user. */
public class JdbcPermissionResolver implements PermissionResolver {

    private static final String ROLES = "SELECT r.id, r.slug, r.name_key FROM tenant_role r JOIN member_role m"
            + " ON m.tenant_id = r.tenant_id AND m.role_id = r.id"
            + " WHERE m.tenant_id = ? AND m.user_id = ? ORDER BY r.slug";

    private static final String ACTIONS = "SELECT DISTINCT a.action FROM tenant_role_action a JOIN member_role m"
            + " ON m.tenant_id = a.tenant_id AND m.role_id = a.role_id"
            + " WHERE m.tenant_id = ? AND m.user_id = ?";

    private static final String MANAGED = "SELECT COUNT(*) FROM tenant_member_rbac WHERE tenant_id = ? AND user_id = ?";

    private static final String MENUS =
            "SELECT DISTINCT i.code, i.kind, i.order_no FROM menu_item i JOIN tenant_role_menu rm"
                    + " ON rm.menu_code = i.code JOIN member_role m"
                    + " ON m.tenant_id = rm.tenant_id AND m.role_id = rm.role_id"
                    + " WHERE m.tenant_id = ? AND m.user_id = ? ORDER BY i.order_no";

    private static final String SCOPES =
            "SELECT DISTINCT s.resource_type, s.kind FROM tenant_role_scope s JOIN member_role m"
                    + " ON m.tenant_id = s.tenant_id AND m.role_id = s.role_id"
                    + " WHERE m.tenant_id = ? AND m.user_id = ?";

    private static final String CUSTOM_IDS =
            "SELECT DISTINCT sr.resource_type, sr.resource_id FROM tenant_role_scope_resource sr"
                    + " JOIN member_role m ON m.tenant_id = sr.tenant_id AND m.role_id = sr.role_id"
                    + " WHERE m.tenant_id = ? AND m.user_id = ?";

    private static final String PLATFORM_ADMIN = "SELECT COUNT(*) FROM platform_admin WHERE user_id = ?";

    private final JdbcTemplate jdbc;

    public JdbcPermissionResolver(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean isManaged(TenantId tenant, String userId) {
        Integer count = jdbc.queryForObject(MANAGED, Integer.class, tenant.toString(), userId);
        return count != null && count > 0;
    }

    @Override
    public PermissionSnapshot resolve(TenantId tenant, String userId) {
        String tenantText = tenant.toString();
        List<RoleRef> roles = jdbc.query(
                ROLES,
                (rs, rowNum) -> new RoleRef(
                        UUID.fromString(rs.getString("id")), rs.getString("slug"), rs.getString("name_key")),
                tenantText,
                userId);
        if (roles.isEmpty()) {
            boolean platformAdmin = isPlatformAdmin(userId);
            return new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), platformAdmin, List.of());
        }

        Set<Action> actions = new LinkedHashSet<>();
        jdbc.query(
                ACTIONS,
                rs -> {
                    actions.add(Action.valueOf(rs.getString(1)));
                },
                tenantText,
                userId);

        Set<String> menus = new LinkedHashSet<>();
        Set<String> buttons = new LinkedHashSet<>();
        jdbc.query(
                MENUS,
                rs -> {
                    if ("PAGE".equals(rs.getString(2))) {
                        menus.add(rs.getString(1));
                    } else {
                        buttons.add(rs.getString(1));
                    }
                },
                tenantText,
                userId);

        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        jdbc.query(
                SCOPES,
                rs -> {
                    ResourceType type = ResourceType.valueOf(rs.getString(1));
                    ResolvedScope current = scopes.getOrDefault(type, ResolvedScope.empty());
                    scopes.put(
                            type,
                            switch (rs.getString(2)) {
                                case "TENANT" -> current.withTenantWide();
                                case "SELF" -> current.withSelf();
                                case "CUSTOM" -> current;
                                default -> throw new IllegalStateException("unknown scope kind " + rs.getString(2));
                            });
                },
                tenantText,
                userId);
        jdbc.query(
                CUSTOM_IDS,
                rs -> {
                    ResourceType type = ResourceType.valueOf(rs.getString(1));
                    ResolvedScope current = scopes.getOrDefault(type, ResolvedScope.empty());
                    scopes.put(type, current.withIds(Set.of(UUID.fromString(rs.getString(2)))));
                },
                tenantText,
                userId);

        return new PermissionSnapshot(actions, menus, buttons, scopes, isPlatformAdmin(userId), List.copyOf(roles));
    }

    private boolean isPlatformAdmin(String userId) {
        Integer count = jdbc.queryForObject(PLATFORM_ADMIN, Integer.class, userId);
        return count != null && count > 0;
    }
}
