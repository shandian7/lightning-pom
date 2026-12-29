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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.MenuCatalog;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceDirectory;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleNotFoundException;
import com.lightningpom.core.security.RolePolicy;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.RoleValidationException;
import com.lightningpom.core.security.RoleWriteStore;
import com.lightningpom.core.security.ScopeKind;
import com.lightningpom.core.security.ScopeSpec;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Creates, revises and deletes tenant roles and their member assignments. */
public final class ManageRolesUseCase {

    public static final String CREATE = "rbac.role.create";
    public static final String UPDATE = "rbac.role.update";
    public static final String DELETE = "rbac.role.delete";
    public static final String ASSIGN = "rbac.member.roles";

    private static final Pattern SLUG = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final Set<String> MENU_CODES =
            MenuCatalog.all().stream().map(menu -> menu.code()).collect(Collectors.toUnmodifiableSet());

    private final RoleWriteStore roles;
    private final RoleStore definitions;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;
    private final ResourceDirectory resources;

    public ManageRolesUseCase(
            RoleWriteStore roles,
            RoleStore definitions,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions) {
        this(roles, definitions, audit, unitOfWork, sessions, null);
    }

    public ManageRolesUseCase(
            RoleWriteStore roles,
            RoleStore definitions,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            ResourceDirectory resources) {
        this.roles = roles;
        this.definitions = definitions;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.sessions = sessions;
        this.resources = resources;
    }

    public RoleDefinition create(
            Principal caller,
            String slug,
            String nameKey,
            Set<Action> actions,
            Set<String> menus,
            Map<ResourceType, ScopeSpec> scopes,
            Instant now) {
        manage(caller);
        validate(caller, slug, nameKey, actions, menus, scopes, true, caller.tenant());
        RoleDefinition created = unitOfWork.run(() -> {
            RoleDefinition role =
                    roles.create(caller.tenant(), slug, nameKey, actions, menus, scopes, caller.id(), now);
            audit.append(AuditEvent.of(
                    caller.tenant(), caller.id(), CREATE, AuditTargets.ROLE + role.id(), detail(role), now));
            return role;
        });
        return created;
    }

    public RoleDefinition update(
            Principal caller,
            UUID roleId,
            long expectedVersion,
            String nameKey,
            Set<Action> actions,
            Set<String> menus,
            Map<ResourceType, ScopeSpec> scopes,
            Instant now) {
        manage(caller);
        validate(caller, null, nameKey, actions, menus, scopes, false, caller.tenant());
        List<UUID> members = roles.memberIds(caller.tenant(), roleId);
        RoleDefinition updated = unitOfWork.run(() -> {
            RoleDefinition role = roles.update(
                    caller.tenant(), roleId, expectedVersion, nameKey, actions, menus, scopes, caller.id(), now);
            audit.append(AuditEvent.of(
                    caller.tenant(), caller.id(), UPDATE, AuditTargets.ROLE + role.id(), detail(role), now));
            for (UUID member : members) {
                sessions.revokeInTenant(member, caller.tenant());
            }
            return role;
        });
        return updated;
    }

    public void delete(Principal caller, UUID roleId, Instant now) {
        manage(caller);
        List<UUID> members = roles.memberIds(caller.tenant(), roleId);
        unitOfWork.run(() -> {
            roles.delete(caller.tenant(), roleId);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    DELETE,
                    AuditTargets.ROLE + roleId,
                    AuditDetails.of("role", roleId.toString(), "members", members.size()),
                    now));
            for (UUID member : members) {
                sessions.revokeInTenant(member, caller.tenant());
            }
            return null;
        });
    }

    public void assignMember(Principal caller, UUID userId, List<UUID> roleIds, Instant now) {
        manage(caller);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_MEMBERSHIP, ResourceType.MEMBERSHIP, caller.tenant(), userId, userId.toString());
        List<UUID> target = roleIds.stream().distinct().toList();
        unitOfWork.run(() -> {
            roles.lockTenant(caller.tenant());
            Map<UUID, RoleDefinition> available = definitions.list(caller.tenant()).stream()
                    .collect(Collectors.toMap(RoleDefinition::id, role -> role));
            PermissionSnapshot actor = RoleBasedAuthorizer.requireActor(caller);
            for (UUID roleId : target) {
                RoleDefinition role = available.get(roleId);
                if (role == null) {
                    throw new RoleNotFoundException("no role " + roleId + " in this tenant");
                }
                RolePolicy.requireSubset(actor, role);
            }
            roles.assignMember(caller.tenant(), userId, target, now);
            // Same transaction as the assignment: the snapshot cache reads this version before trusting a copy.
            roles.bumpPermissionVersion(caller.tenant(), userId);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ASSIGN,
                    AuditTargets.USER + userId,
                    AuditDetails.of(
                            "roles",
                            target.stream().map(UUID::toString).sorted().toList(),
                            "signedOut",
                            true),
                    now));
            sessions.revokeInTenant(userId, caller.tenant());
            return null;
        });
    }

    private void manage(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_MEMBERSHIP, caller.tenant());
    }

    private void validate(
            Principal caller,
            String slug,
            String nameKey,
            Set<Action> actions,
            Set<String> menus,
            Map<ResourceType, ScopeSpec> scopes,
            boolean creating,
            TenantId tenant) {
        validateBasics(slug, nameKey, actions, menus, scopes, creating);
        validateMenus(menus, actions);
        validateScopes(scopes);
        PermissionSnapshot actor = RoleBasedAuthorizer.requireActor(caller);
        RolePolicy.requireSubset(actor, actions, scopes);
        validateResourceIds(tenant, scopes);
    }

    private static void validateBasics(
            String slug,
            String nameKey,
            Set<Action> actions,
            Set<String> menus,
            Map<ResourceType, ScopeSpec> scopes,
            boolean creating) {
        if (creating && (slug == null || !SLUG.matcher(slug).matches())) {
            throw new RoleValidationException(
                    "ROLE_SLUG_INVALID", "a role slug is 1-64 lower-case letters, digits or hyphens");
        }
        if (nameKey == null || nameKey.isBlank() || nameKey.length() > 128) {
            throw new RoleValidationException("INVALID_ROLE", "a role name key is 1-128 characters");
        }
        if (actions == null || menus == null || scopes == null) {
            throw new RoleValidationException("INVALID_ACTION", "actions, menus and scopes are required");
        }
        validatePlatformActions(actions);
    }

    private static void validatePlatformActions(Set<Action> actions) {
        Set<Action> platform = new HashSet<>(actions);
        platform.retainAll(Action.platformOnly());
        if (!platform.isEmpty()) {
            throw new RoleValidationException(
                    "PLATFORM_ACTION_IN_ROLE", "platform actions cannot be attached to a tenant role: " + platform);
        }
    }

    private static void validateMenus(Set<String> menus, Set<Action> actions) {
        for (String menu : menus) {
            if (!MENU_CODES.contains(menu)) {
                throw new RoleValidationException("INVALID_MENU", "unknown menu code " + menu);
            }
            MenuCatalog.all().stream()
                    .filter(candidate -> candidate.code().equals(menu))
                    .findFirst()
                    .filter(candidate -> candidate.action() != null)
                    .filter(candidate -> !actions.contains(candidate.action()))
                    .ifPresent(candidate -> {
                        throw new RoleValidationException(
                                "BUTTON_WITHOUT_ACTION",
                                "button " + menu + " needs action " + candidate.action() + " in the same role");
                    });
        }
    }

    private static void validateScopes(Map<ResourceType, ScopeSpec> scopes) {
        for (Map.Entry<ResourceType, ScopeSpec> entry : scopes.entrySet()) {
            if (entry.getValue().kind() == ScopeKind.SELF && !entry.getKey().supportsSelf()) {
                throw new RoleValidationException(
                        "SCOPE_SELF_UNSUPPORTED", entry.getKey() + " has no owner column for a SELF scope");
            }
            if (entry.getValue().kind() == ScopeKind.CUSTOM
                    && entry.getValue().ids().isEmpty()) {
                throw new RoleValidationException("CUSTOM_SCOPE_EMPTY", "a CUSTOM scope needs at least one id");
            }
            if (entry.getValue().kind() == ScopeKind.CUSTOM
                    && entry.getValue().ids().size() > 500) {
                throw new RoleValidationException("CUSTOM_SCOPE_TOO_LARGE", "a CUSTOM scope holds at most 500 ids");
            }
        }
    }

    private void validateResourceIds(TenantId tenant, Map<ResourceType, ScopeSpec> scopes) {
        if (resources == null) {
            return;
        }
        for (Map.Entry<ResourceType, ScopeSpec> entry : scopes.entrySet()) {
            if (entry.getValue().kind() != ScopeKind.CUSTOM || !entry.getKey().hasDirectory()) {
                continue;
            }
            Set<UUID> missing =
                    resources.missing(tenant, entry.getKey(), entry.getValue().ids());
            if (!missing.isEmpty()) {
                throw new RoleValidationException(
                        "CUSTOM_SCOPE_FOREIGN_ID",
                        "CUSTOM " + entry.getKey() + " ids are not rows of this tenant: " + missing);
            }
        }
    }

    private static String detail(RoleDefinition role) {
        return AuditDetails.of(
                "role",
                role.slug(),
                "actions",
                role.actions().size(),
                "menus",
                role.menus().size(),
                "scopes",
                new TreeMap<>(role.scopes()).keySet().stream().map(Enum::name).toList());
    }
}
