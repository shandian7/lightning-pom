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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleValidationException;
import com.lightningpom.core.security.ScopeKind;
import com.lightningpom.core.security.ScopeSpec;
import com.lightningpom.identity.core.usecase.ListRolesUseCase;
import com.lightningpom.identity.core.usecase.ManageRolesUseCase;
import com.lightningpom.identity.core.usecase.ReadMemberRolesUseCase;
import java.time.Clock;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Reads and revises the tenant's role definitions. */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public class RoleController {

    private final ListRolesUseCase reads;
    private final ReadMemberRolesUseCase memberReads;
    private final ManageRolesUseCase writes;
    private final Clock clock;

    public RoleController(
            ListRolesUseCase reads, ReadMemberRolesUseCase memberReads, ManageRolesUseCase writes, Clock clock) {
        this.reads = reads;
        this.memberReads = memberReads;
        this.writes = writes;
        this.clock = clock;
    }

    @GetMapping(path = "/roles")
    public List<RoleDefinitionView> list(@AuthenticationPrincipal Principal caller) {
        return reads.list(caller).stream().map(RoleController::view).toList();
    }

    @PostMapping(path = "/roles", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public RoleDefinitionView create(@AuthenticationPrincipal Principal caller, @RequestBody CreateRoleBody body) {
        return view(writes.create(
                caller,
                body.slug(),
                body.nameKey(),
                actions(body.actions()),
                Set.copyOf(body.menus()),
                scopes(body.scopes()),
                clock.instant()));
    }

    @PutMapping(path = "/roles/{roleId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public RoleDefinitionView update(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID roleId, @RequestBody UpdateRoleBody body) {
        return view(writes.update(
                caller,
                roleId,
                body.expectedVersion(),
                body.nameKey(),
                actions(body.actions()),
                Set.copyOf(body.menus()),
                scopes(body.scopes()),
                clock.instant()));
    }

    @DeleteMapping(path = "/roles/{roleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID roleId) {
        writes.delete(caller, roleId, clock.instant());
    }

    @GetMapping(path = "/members/{userId}/roles")
    public MemberRolesView memberRoles(@AuthenticationPrincipal Principal caller, @PathVariable UUID userId) {
        return new MemberRolesView(
                memberReads.list(caller, userId).stream().map(UUID::toString).toList());
    }

    @PutMapping(path = "/members/{userId}/roles", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void assign(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID userId, @RequestBody AssignRolesBody body) {
        writes.assignMember(
                caller,
                userId,
                body.roles().stream().map(UUID::fromString).distinct().toList(),
                clock.instant());
    }

    private static Set<Action> actions(List<String> names) {
        Set<Action> out = new LinkedHashSet<>();
        for (String name : names) {
            out.add(Action.valueOf(name));
        }
        return out;
    }

    private static Map<ResourceType, ScopeSpec> scopes(List<RoleScopeBody> bodies) {
        Map<ResourceType, ScopeSpec> out = new EnumMap<>(ResourceType.class);
        for (RoleScopeBody body : bodies) {
            ResourceType type;
            ScopeKind kind;
            try {
                type = ResourceType.valueOf(body.resourceType());
                kind = ScopeKind.valueOf(body.kind());
            } catch (RuntimeException _) {
                throw new RoleValidationException(
                        "INVALID_RESOURCE_TYPE", "resourceType/kind is not a known scope value");
            }
            List<String> raw = body.ids() == null ? List.of() : body.ids();
            Set<UUID> ids = new LinkedHashSet<>();
            for (String id : raw) {
                try {
                    ids.add(UUID.fromString(id));
                } catch (RuntimeException _) {
                    throw new RoleValidationException("INVALID_RESOURCE_ID", "a scope id is not a UUID");
                }
            }
            if (out.put(type, new ScopeSpec(kind, ids)) != null) {
                throw new RoleValidationException(
                        "INVALID_SCOPE_DUPLICATE", "a resource type may appear only once in a role");
            }
        }
        return out;
    }

    private static RoleDefinitionView view(RoleDefinition role) {
        Map<String, RoleScopeView> scopes = new TreeMap<>();
        role.scopes()
                .forEach((type, scope) -> scopes.put(
                        type.name(),
                        new RoleScopeView(
                                scope.kind().name(),
                                scope.ids().stream()
                                        .map(UUID::toString)
                                        .sorted()
                                        .toList())));
        return new RoleDefinitionView(
                role.id().toString(),
                role.slug(),
                role.nameKey(),
                role.builtin(),
                role.version(),
                role.actions().stream().map(Enum::name).sorted().toList(),
                role.menus().stream().sorted().toList(),
                scopes);
    }

    public record CreateRoleBody(
            String slug, String nameKey, List<String> actions, List<String> menus, List<RoleScopeBody> scopes) {

        public CreateRoleBody {
            actions = List.copyOf(actions);
            menus = List.copyOf(menus);
            scopes = List.copyOf(scopes);
        }
    }

    public record UpdateRoleBody(
            String nameKey,
            List<String> actions,
            List<String> menus,
            List<RoleScopeBody> scopes,
            Long expectedVersion) {

        public UpdateRoleBody {
            if (expectedVersion == null) {
                throw new IllegalArgumentException("expectedVersion is required; an omitted version must not become 0");
            }
            actions = List.copyOf(actions);
            menus = List.copyOf(menus);
            scopes = List.copyOf(scopes);
        }
    }

    public record RoleScopeBody(String resourceType, String kind, List<String> ids) {
        public RoleScopeBody {
            ids = ids == null ? List.of() : List.copyOf(ids);
        }
    }

    public record MemberRolesView(List<String> roleIds) {}

    public record AssignRolesBody(List<String> roles) {
        public AssignRolesBody {
            roles = List.copyOf(roles);
        }
    }

    public record RoleDefinitionView(
            String id,
            String slug,
            String nameKey,
            boolean builtin,
            long version,
            List<String> actions,
            List<String> menus,
            Map<String, RoleScopeView> scopes) {

        public RoleDefinitionView {
            actions = List.copyOf(actions);
            menus = List.copyOf(menus);
            scopes = Map.copyOf(scopes);
        }
    }

    public record RoleScopeView(String kind, List<String> ids) {
        public RoleScopeView {
            ids = List.copyOf(ids);
        }
    }
}
