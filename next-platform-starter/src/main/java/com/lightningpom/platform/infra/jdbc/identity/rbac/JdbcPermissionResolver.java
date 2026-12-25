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
package com.lightningpom.platform.infra.jdbc.identity.rbac;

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
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * JDBC half of PermissionResolver. Every query is scoped by the caller's tenant and user.
 *
 * <p>The snapshot is cached per (tenant,user) against the pair's {@code tenant_member_rbac.version}: a read
 * costs one small indexed lookup, and a write bumps the version inside the same unit of work, so the next
 * request misses and rebuilds. Version comparison - not time or node-local knowledge - is what makes the
 * cache safe on a cluster too: another node holding an older copy simply reads a newer version and rebuilds.
 * Pairs with no marker row (nothing dynamic to manage) are never cached, and the map ages entries out after
 * {@link #TTL_MILLIS} as a backstop against a missed bump.
 */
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

    private static final String VERSION = "SELECT version FROM tenant_member_rbac WHERE tenant_id = ? AND user_id = ?";

    /** Backstop expiry; a bump that was somehow lost degrades to a bounded stale window rather than forever. */
    private static final long TTL_MILLIS = 30_000L;

    /** Above this many pairs, stale entries are swept on insert. One console operator is one entry. */
    private static final int SWEEP_THRESHOLD = 2048;

    private record CacheKey(String tenant, String userId) {}

    private record Cached(PermissionSnapshot snapshot, long version, long storedAtEpochMillis) {}

    private final JdbcTemplate jdbc;
    private final ConcurrentHashMap<CacheKey, Cached> cache = new ConcurrentHashMap<>();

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
        long version = readVersion(tenant.toString(), userId);
        CacheKey key = new CacheKey(tenant.toString(), userId);
        if (version >= 0) {
            Cached hit = cache.get(key);
            if (hit != null && hit.version() == version && ageOf(hit) < TTL_MILLIS) {
                return hit.snapshot();
            }
        }
        PermissionSnapshot built = buildSnapshot(tenant.toString(), userId);
        if (version >= 0) {
            cache.put(key, new Cached(built, version, System.currentTimeMillis()));
            if (cache.size() > SWEEP_THRESHOLD) {
                cache.entrySet().removeIf(entry -> ageOf(entry.getValue()) >= TTL_MILLIS);
            }
        }
        return built;
    }

    /** The pair's version, or -1 when no marker row exists (nothing dynamic governs them; nothing to cache). */
    private long readVersion(String tenant, String userId) {
        List<Long> versions = jdbc.query(VERSION, (row, number) -> row.getLong(1), tenant, userId);
        return versions.stream().findFirst().orElse(-1L);
    }

    private PermissionSnapshot buildSnapshot(String tenantText, String userId) {
        List<RoleRef> roles = jdbc.query(
                ROLES,
                (rs, _) -> new RoleRef(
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

    private long ageOf(Cached cached) {
        return System.currentTimeMillis() - cached.storedAtEpochMillis();
    }

    private boolean isPlatformAdmin(String userId) {
        Integer count = jdbc.queryForObject(PLATFORM_ADMIN, Integer.class, userId);
        return count != null && count > 0;
    }
}
