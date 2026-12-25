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
import com.lightningpom.core.security.RoleBuiltinException;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleNotFoundException;
import com.lightningpom.core.security.RoleSlugTakenException;
import com.lightningpom.core.security.RoleVersionConflictException;
import com.lightningpom.core.security.RoleWriteStore;
import com.lightningpom.core.security.ScopeSpec;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.identity.FullRoleInvariant;
import com.lightningpom.platform.infra.jdbc.identity.rbac.TenantRbacLock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** JDBC role writes. The tenant lock row serialises every mutation; the invariant is checked inside it. */
public class JdbcRoleWriteStore implements RoleWriteStore {

    private static final String INSERT_ROLE =
            "INSERT INTO tenant_role (id, tenant_id, template_id, slug, name_key, builtin, version,"
                    + " created_at_epoch_millis, created_by) VALUES (?, ?, NULL, ?, ?, 0, 0, ?, ?)";

    private static final String SELECT_ROLE =
            "SELECT slug, name_key, builtin, version FROM tenant_role WHERE tenant_id = ? AND id = ?";

    private static final String UPDATE_ROLE =
            "UPDATE tenant_role SET name_key = ?, version = version + 1 WHERE tenant_id = ? AND id = ?"
                    + " AND version = ?";

    private static final String DELETE_ROLE = "DELETE FROM tenant_role WHERE tenant_id = ? AND id = ?";

    private static final String BUMP_PERMISSION_VERSION =
            "UPDATE tenant_member_rbac SET version = version + 1 WHERE tenant_id = ? AND user_id = ?";

    private static final String INSERT_ACTION =
            "INSERT INTO tenant_role_action (tenant_id, role_id, action) VALUES (?, ?, ?)";

    private static final String INSERT_MENU =
            "INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code) VALUES (?, ?, ?)";

    private static final String INSERT_SCOPE =
            "INSERT INTO tenant_role_scope (tenant_id, role_id, resource_type, kind) VALUES (?, ?, ?, ?)";

    private static final String INSERT_SCOPE_RESOURCE =
            "INSERT INTO tenant_role_scope_resource (tenant_id, role_id, resource_type, resource_id)"
                    + " VALUES (?, ?, ?, ?)";

    private static final String DELETE_ACTIONS = "DELETE FROM tenant_role_action WHERE tenant_id = ? AND role_id = ?";
    private static final String DELETE_MENUS = "DELETE FROM tenant_role_menu WHERE tenant_id = ? AND role_id = ?";
    private static final String DELETE_SCOPE_RESOURCES =
            "DELETE FROM tenant_role_scope_resource WHERE tenant_id = ? AND role_id = ?";
    private static final String DELETE_SCOPES = "DELETE FROM tenant_role_scope WHERE tenant_id = ? AND role_id = ?";
    private static final String DELETE_MEMBER_ROLES = "DELETE FROM member_role WHERE tenant_id = ? AND user_id = ?";
    private static final String INSERT_MEMBER_ROLE =
            "INSERT INTO member_role (tenant_id, user_id, role_id, created_at_epoch_millis) VALUES (?, ?, ?, ?)";
    private static final String MARK_MEMBER =
            "INSERT INTO tenant_member_rbac (tenant_id, user_id, marked_at_epoch_millis)"
                    + " SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM tenant_member_rbac"
                    + " WHERE tenant_id = ? AND user_id = ?)";
    private static final String SELECT_MEMBERS =
            "SELECT user_id FROM member_role WHERE tenant_id = ? AND role_id = ? ORDER BY user_id";
    private static final String COUNT_ACTIVE_MEMBER =
            "SELECT COUNT(*) FROM app_membership am JOIN app_user au ON au.id = am.user_id"
                    + " WHERE am.tenant_id = ? AND am.user_id = ? AND au.status = 'ACTIVE'";
    private static final String COUNT_ROLE = "SELECT COUNT(*) FROM tenant_role WHERE tenant_id = ? AND id = ?";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final JdbcRoleStore reads;
    private final FullRoleInvariant fullRoles;

    public JdbcRoleWriteStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.reads = new JdbcRoleStore(jdbc);
        this.fullRoles = new FullRoleInvariant(jdbc);
    }

    @Override
    public RoleDefinition create(
            TenantId tenant,
            String slug,
            String nameKey,
            Set<Action> actions,
            Set<String> menus,
            Map<ResourceType, ScopeSpec> scopes,
            String actor,
            Instant now) {
        return transaction.execute(status -> {
            TenantRbacLock.lock(jdbc, tenant);
            UUID id = UUID.randomUUID();
            try {
                jdbc.update(INSERT_ROLE, id.toString(), tenant.toString(), slug, nameKey, now.toEpochMilli(), actor);
            } catch (DataAccessException taken) {
                if (ConstraintViolations.isUniqueViolationOnRoleSlug(taken)) {
                    throw new RoleSlugTakenException("a role with slug " + slug + " already exists in this tenant");
                }
                throw taken;
            }
            writeChildren(tenant, id, actions, menus, scopes);
            assertFullRoleInvariant(tenant);
            return read(tenant, id);
        });
    }

    @Override
    public RoleDefinition update(
            TenantId tenant,
            UUID roleId,
            long expectedVersion,
            String nameKey,
            Set<Action> actions,
            Set<String> menus,
            Map<ResourceType, ScopeSpec> scopes,
            String actor,
            Instant now) {
        return transaction.execute(status -> {
            TenantRbacLock.lock(jdbc, tenant);
            RoleRow row = row(tenant, roleId);
            if (row.version() != expectedVersion) {
                throw new RoleVersionConflictException(
                        "role moved from version " + expectedVersion + " to " + row.version());
            }
            if (jdbc.update(UPDATE_ROLE, nameKey, tenant.toString(), roleId.toString(), expectedVersion) == 0) {
                throw new RoleVersionConflictException("role moved while this update was running");
            }
            clearChildren(tenant, roleId);
            writeChildren(tenant, roleId, actions, menus, scopes);
            assertFullRoleInvariant(tenant);
            return read(tenant, roleId);
        });
    }

    @Override
    public void delete(TenantId tenant, UUID roleId) {
        transaction.executeWithoutResult(status -> {
            TenantRbacLock.lock(jdbc, tenant);
            RoleRow row = row(tenant, roleId);
            if (row.builtin()) {
                throw new RoleBuiltinException("the built-in role " + row.slug() + " cannot be deleted");
            }
            long markedAt = System.currentTimeMillis();
            for (UUID member : memberIds(tenant, roleId)) {
                jdbc.update(
                        MARK_MEMBER,
                        tenant.toString(),
                        member.toString(),
                        markedAt,
                        tenant.toString(),
                        member.toString());
            }
            jdbc.update(DELETE_ROLE, tenant.toString(), roleId.toString());
            assertFullRoleInvariant(tenant);
        });
    }

    @Override
    public void lockTenant(TenantId tenant) {
        transaction.executeWithoutResult(status -> TenantRbacLock.lock(jdbc, tenant));
    }

    @Override
    public void assignMember(TenantId tenant, UUID userId, List<UUID> roleIds, Instant now) {
        List<UUID> target = roleIds.stream().distinct().toList();
        transaction.executeWithoutResult(status -> {
            TenantRbacLock.lock(jdbc, tenant);
            Integer active =
                    jdbc.queryForObject(COUNT_ACTIVE_MEMBER, Integer.class, tenant.toString(), userId.toString());
            if (active == null || active == 0) {
                throw new IllegalArgumentException("the target account is not an active member of this tenant");
            }
            for (UUID roleId : target) {
                Integer exists = jdbc.queryForObject(COUNT_ROLE, Integer.class, tenant.toString(), roleId.toString());
                if (exists == null || exists == 0) {
                    throw new RoleNotFoundException("no role " + roleId + " in this tenant");
                }
            }
            jdbc.update(
                    MARK_MEMBER,
                    tenant.toString(),
                    userId.toString(),
                    now.toEpochMilli(),
                    tenant.toString(),
                    userId.toString());
            jdbc.update(DELETE_MEMBER_ROLES, tenant.toString(), userId.toString());
            for (UUID roleId : target) {
                jdbc.update(
                        INSERT_MEMBER_ROLE,
                        tenant.toString(),
                        userId.toString(),
                        roleId.toString(),
                        now.toEpochMilli());
            }
            assertFullRoleInvariant(tenant);
        });
    }

    @Override
    public List<UUID> memberIds(TenantId tenant, UUID roleId) {
        List<UUID> out = new ArrayList<>();
        for (String id : jdbc.queryForList(SELECT_MEMBERS, String.class, tenant.toString(), roleId.toString())) {
            out.add(UUID.fromString(id));
        }
        return List.copyOf(out);
    }

    @Override
    public void bumpPermissionVersion(TenantId tenant, UUID userId) {
        jdbc.update(BUMP_PERMISSION_VERSION, tenant.toString(), userId.toString());
    }

    private RoleRow row(TenantId tenant, UUID roleId) {
        List<RoleRow> rows = jdbc.query(
                SELECT_ROLE,
                (rs, _) -> new RoleRow(
                        rs.getString("slug"),
                        rs.getString("name_key"),
                        rs.getBoolean("builtin"),
                        rs.getLong("version")),
                tenant.toString(),
                roleId.toString());
        if (rows.isEmpty()) {
            throw new RoleNotFoundException("no role " + roleId + " in this tenant");
        }
        return rows.getFirst();
    }

    private RoleDefinition read(TenantId tenant, UUID roleId) {
        return reads.list(tenant).stream()
                .filter(role -> role.id().equals(roleId))
                .findFirst()
                .orElseThrow(() -> new RoleNotFoundException("no role " + roleId + " in this tenant"));
    }

    private void writeChildren(
            TenantId tenant, UUID roleId, Set<Action> actions, Set<String> menus, Map<ResourceType, ScopeSpec> scopes) {
        for (Action action : actions) {
            jdbc.update(INSERT_ACTION, tenant.toString(), roleId.toString(), action.name());
        }
        for (String menu : menus) {
            jdbc.update(INSERT_MENU, tenant.toString(), roleId.toString(), menu);
        }
        for (Map.Entry<ResourceType, ScopeSpec> entry : scopes.entrySet()) {
            ScopeSpec scope = entry.getValue();
            jdbc.update(
                    INSERT_SCOPE,
                    tenant.toString(),
                    roleId.toString(),
                    entry.getKey().name(),
                    scope.kind().name());
            for (UUID resourceId : scope.ids()) {
                jdbc.update(
                        INSERT_SCOPE_RESOURCE,
                        tenant.toString(),
                        roleId.toString(),
                        entry.getKey().name(),
                        resourceId.toString());
            }
        }
    }

    private void clearChildren(TenantId tenant, UUID roleId) {
        jdbc.update(DELETE_ACTIONS, tenant.toString(), roleId.toString());
        jdbc.update(DELETE_MENUS, tenant.toString(), roleId.toString());
        jdbc.update(DELETE_SCOPE_RESOURCES, tenant.toString(), roleId.toString());
        jdbc.update(DELETE_SCOPES, tenant.toString(), roleId.toString());
    }

    /** After every role/member write: a full role exists and an active member holds one. */
    private void assertFullRoleInvariant(TenantId tenant) {
        fullRoles.assertFullRoleHolder(tenant);
    }

    private record RoleRow(String slug, String nameKey, boolean builtin, long version) {}
}
