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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.ScopeKind;
import com.lightningpom.core.security.ScopeSpec;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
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

    private static final String ACTIONS =
            "SELECT role_id, action FROM tenant_role_action WHERE tenant_id = ? ORDER BY role_id, action";

    private static final String MENUS =
            "SELECT role_id, menu_code FROM tenant_role_menu WHERE tenant_id = ? ORDER BY role_id, menu_code";

    private static final String SCOPES =
            "SELECT role_id, resource_type, kind FROM tenant_role_scope WHERE tenant_id = ? ORDER BY role_id, resource_type";

    private static final String MEMBER_ROLE_IDS =
            "SELECT role_id FROM member_role WHERE tenant_id = ? AND user_id = ? ORDER BY role_id";

    private static final String CUSTOM_IDS =
            "SELECT role_id, resource_type, resource_id FROM tenant_role_scope_resource WHERE tenant_id = ?"
                    + " ORDER BY role_id, resource_type, resource_id";

    private final JdbcTemplate jdbc;

    public JdbcRoleStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<RoleDefinition> list(TenantId tenant) {
        String tenantId = tenant.toString();
        List<RoleRow> rows = jdbc.query(
                ROLES,
                (rs, _) -> new RoleRow(
                        rs.getString("id"),
                        rs.getString("slug"),
                        rs.getString("name_key"),
                        rs.getBoolean("builtin"),
                        rs.getLong("version")),
                tenantId);
        if (rows.isEmpty()) {
            return List.of();
        }

        Map<String, Set<Action>> actions = new HashMap<>();
        jdbc.query(
                ACTIONS,
                rs -> {
                    actions.computeIfAbsent(rs.getString("role_id"), _ -> new LinkedHashSet<>())
                            .add(Action.valueOf(rs.getString("action")));
                },
                tenantId);
        Map<String, Set<String>> menus = new HashMap<>();
        jdbc.query(
                MENUS,
                rs -> {
                    menus.computeIfAbsent(rs.getString("role_id"), _ -> new LinkedHashSet<>())
                            .add(rs.getString("menu_code"));
                },
                tenantId);
        Map<String, Map<ResourceType, ScopeKind>> scopeKinds = new HashMap<>();
        jdbc.query(
                SCOPES,
                rs -> {
                    scopeKinds
                            .computeIfAbsent(rs.getString("role_id"), _ -> new EnumMap<>(ResourceType.class))
                            .put(
                                    ResourceType.valueOf(rs.getString("resource_type")),
                                    ScopeKind.valueOf(rs.getString("kind")));
                },
                tenantId);
        Map<String, Map<ResourceType, Set<UUID>>> customIds = new HashMap<>();
        jdbc.query(
                CUSTOM_IDS,
                rs -> {
                    customIds
                            .computeIfAbsent(rs.getString("role_id"), _ -> new HashMap<>())
                            .computeIfAbsent(
                                    ResourceType.valueOf(rs.getString("resource_type")), _ -> new LinkedHashSet<>())
                            .add(UUID.fromString(rs.getString("resource_id")));
                },
                tenantId);

        List<RoleDefinition> out = new ArrayList<>(rows.size());
        for (RoleRow row : rows) {
            Map<ResourceType, ScopeSpec> scopes = new EnumMap<>(ResourceType.class);
            for (Map.Entry<ResourceType, ScopeKind> entry :
                    scopeKinds.getOrDefault(row.id(), Map.of()).entrySet()) {
                ScopeKind kind = entry.getValue();
                Set<UUID> ids = kind == ScopeKind.CUSTOM
                        ? customIds.getOrDefault(row.id(), Map.of()).getOrDefault(entry.getKey(), Set.of())
                        : Set.of();
                scopes.put(entry.getKey(), new ScopeSpec(kind, ids));
            }
            out.add(new RoleDefinition(
                    UUID.fromString(row.id()),
                    tenant,
                    row.slug(),
                    row.nameKey(),
                    row.builtin(),
                    row.version(),
                    actions.getOrDefault(row.id(), Set.of()),
                    menus.getOrDefault(row.id(), Set.of()),
                    scopes));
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
}
