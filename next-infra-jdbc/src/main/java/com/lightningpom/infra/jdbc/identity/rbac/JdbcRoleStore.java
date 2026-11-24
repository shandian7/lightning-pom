package com.lightningpom.infra.jdbc.identity.rbac;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.ScopeKind;
import com.lightningpom.core.security.ScopeSpec;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Reads the tenant role configuration. Every query is tenant-scoped. */
public class JdbcRoleStore implements RoleStore {

    private static final String ROLES =
            "SELECT id, slug, name_key, builtin, version FROM tenant_role WHERE tenant_id = ? ORDER BY slug";

    private static final String ACTIONS = "SELECT action FROM tenant_role_action WHERE tenant_id = ? AND role_id = ?";

    private static final String MENUS =
            "SELECT menu_code FROM tenant_role_menu WHERE tenant_id = ? AND role_id = ? ORDER BY menu_code";

    private static final String SCOPES =
            "SELECT resource_type, kind FROM tenant_role_scope WHERE tenant_id = ? AND role_id = ?";

    private static final String MEMBER_ROLE_IDS =
            "SELECT role_id FROM member_role WHERE tenant_id = ? AND user_id = ? ORDER BY role_id";

    private static final String CUSTOM_IDS =
            "SELECT resource_id FROM tenant_role_scope_resource WHERE tenant_id = ? AND role_id = ?"
                    + " AND resource_type = ? ORDER BY resource_id";

    private final JdbcTemplate jdbc;

    public JdbcRoleStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<RoleDefinition> list(TenantId tenant) {
        List<RoleRow> rows = jdbc.query(
                ROLES,
                (rs, rowNum) -> new RoleRow(
                        rs.getString("id"),
                        rs.getString("slug"),
                        rs.getString("name_key"),
                        rs.getBoolean("builtin"),
                        rs.getLong("version")),
                tenant.toString());
        List<RoleDefinition> out = new ArrayList<>(rows.size());
        for (RoleRow row : rows) {
            out.add(new RoleDefinition(
                    UUID.fromString(row.id()),
                    tenant,
                    row.slug(),
                    row.nameKey(),
                    row.builtin(),
                    row.version(),
                    actions(tenant, row.id()),
                    menus(tenant, row.id()),
                    scopes(tenant, row.id())));
        }
        return List.copyOf(out);
    }

    @Override
    public List<UUID> memberRoleIds(TenantId tenant, UUID userId) {
        return jdbc.queryForList(MEMBER_ROLE_IDS, String.class, tenant.toString(), userId.toString()).stream()
                .map(UUID::fromString)
                .toList();
    }

    private record RoleRow(String id, String slug, String nameKey, boolean builtin, long version) {}

    private Set<Action> actions(TenantId tenant, String roleId) {
        Set<Action> out = new LinkedHashSet<>();
        for (String name : jdbc.queryForList(ACTIONS, String.class, tenant.toString(), roleId)) {
            out.add(Action.valueOf(name));
        }
        return out;
    }

    private Set<String> menus(TenantId tenant, String roleId) {
        return new LinkedHashSet<>(jdbc.queryForList(MENUS, String.class, tenant.toString(), roleId));
    }

    private Map<ResourceType, ScopeSpec> scopes(TenantId tenant, String roleId) {
        Map<ResourceType, ScopeSpec> out = new EnumMap<>(ResourceType.class);
        jdbc.query(
                SCOPES,
                rs -> {
                    ResourceType type = ResourceType.valueOf(rs.getString("resource_type"));
                    ScopeKind kind = ScopeKind.valueOf(rs.getString("kind"));
                    if (kind == ScopeKind.CUSTOM) {
                        List<String> raw =
                                jdbc.queryForList(CUSTOM_IDS, String.class, tenant.toString(), roleId, type.name());
                        Set<UUID> ids = new LinkedHashSet<>();
                        for (String id : raw) {
                            ids.add(UUID.fromString(id));
                        }
                        out.put(type, new ScopeSpec(kind, ids));
                    } else {
                        out.put(type, new ScopeSpec(kind, Set.of()));
                    }
                },
                tenant.toString(),
                roleId);
        return out;
    }
}
