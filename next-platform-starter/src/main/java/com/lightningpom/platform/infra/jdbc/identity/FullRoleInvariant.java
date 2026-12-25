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
package com.lightningpom.platform.infra.jdbc.identity;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.LastFullRoleException;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RolePolicy;
import com.lightningpom.core.security.ScopeKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;

/** Checks that a tenant still has a full role and an active member who holds one. */
public final class FullRoleInvariant {

    private static final String ROLE_IDS = "SELECT id FROM tenant_role WHERE tenant_id = ?";
    private static final String ACTIONS = "SELECT role_id, action FROM tenant_role_action WHERE tenant_id = ?";
    private static final String SCOPES =
            "SELECT role_id, resource_type, kind FROM tenant_role_scope WHERE tenant_id = ?";
    private static final String COUNT_ACTIVE_HOLDERS = "SELECT COUNT(DISTINCT mr.user_id) FROM member_role mr"
            + " JOIN app_membership am ON am.tenant_id = mr.tenant_id AND am.user_id = mr.user_id"
            + " JOIN app_user au ON au.id = mr.user_id"
            + " WHERE mr.tenant_id = ? AND mr.role_id IN (";

    private final JdbcTemplate jdbc;

    public FullRoleInvariant(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void assertFullRoleHolder(TenantId tenant) {
        assertFullRoleHolder(tenant, true);
    }

    /** Legacy-only and first-boot paths may run before RoleBootstrap has created any role rows. */
    public void assertFullRoleHolderIfInitialized(TenantId tenant) {
        assertFullRoleHolder(tenant, false);
    }

    private void assertFullRoleHolder(TenantId tenant, boolean requireRole) {
        String tenantId = tenant.toString();
        List<String> roleIds = jdbc.queryForList(ROLE_IDS, String.class, tenantId);
        if (roleIds.isEmpty()) {
            if (requireRole) {
                throw new LastFullRoleException("this write would leave the tenant without a full role");
            }
            return;
        }

        Map<String, Set<Action>> actions = new HashMap<>();
        jdbc.query(
                ACTIONS,
                rs -> {
                    actions.computeIfAbsent(rs.getString("role_id"), _ -> new LinkedHashSet<>())
                            .add(Action.valueOf(rs.getString("action")));
                },
                tenantId);
        Map<String, Map<ResourceType, ScopeKind>> scopes = new HashMap<>();
        jdbc.query(
                SCOPES,
                rs -> {
                    scopes.computeIfAbsent(rs.getString("role_id"), _ -> new EnumMap<>(ResourceType.class))
                            .put(
                                    ResourceType.valueOf(rs.getString("resource_type")),
                                    ScopeKind.valueOf(rs.getString("kind")));
                },
                tenantId);

        List<String> fullRoleIds = roleIds.stream()
                .filter(id ->
                        RolePolicy.isFullByKind(actions.getOrDefault(id, Set.of()), scopes.getOrDefault(id, Map.of())))
                .toList();
        if (fullRoleIds.isEmpty()) {
            throw new LastFullRoleException("this write would leave the tenant without a full role");
        }

        String placeholders = String.join(",", Collections.nCopies(fullRoleIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(fullRoleIds);
        Integer holders = jdbc.queryForObject(
                COUNT_ACTIVE_HOLDERS + placeholders + ") AND au.status = 'ACTIVE'", Integer.class, args.toArray());
        if (holders == null || holders == 0) {
            throw new LastFullRoleException("this write would leave no active member holding a full role");
        }
    }
}
