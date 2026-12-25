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

import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.identity.core.usecase.ViewPermissionsUseCase;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own effective permissions; the frontend uses it to render menus and buttons. */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public class PermissionController {

    private final ViewPermissionsUseCase permissions;

    public PermissionController(ViewPermissionsUseCase permissions) {
        this.permissions = permissions;
    }

    @GetMapping(path = "/me/permissions")
    public PermissionView mine(@AuthenticationPrincipal Principal caller) {
        PermissionSnapshot snapshot = permissions.view(caller);
        List<RoleView> roles = snapshot.roles().stream()
                .map(role -> new RoleView(role.id().toString(), role.slug(), role.nameKey()))
                .toList();
        List<String> actions =
                snapshot.actions().stream().map(Enum::name).sorted().toList();
        List<String> menus = snapshot.menus().stream().sorted().toList();
        List<String> buttons = snapshot.buttons().stream().sorted().toList();
        Map<String, ScopeView> scopes = new TreeMap<>();
        snapshot.scopes().forEach((type, scope) -> scopes.put(type.name(), scope(scope)));
        return new PermissionView(
                caller.id(),
                caller.tenant().toString(),
                snapshot.platformAdmin(),
                roles,
                actions,
                menus,
                buttons,
                scopes);
    }

    private static ScopeView scope(ResolvedScope scope) {
        if (scope.tenantWide()) {
            return new ScopeView("TENANT", false, List.of());
        }
        List<String> ids = new ArrayList<>(
                scope.ids().stream().map(UUID::toString).sorted().toList());
        if (scope.self() && ids.isEmpty()) {
            return new ScopeView("SELF", false, List.of());
        }
        return new ScopeView("CUSTOM", scope.self(), List.copyOf(ids));
    }

    public record PermissionView(
            String userId,
            String tenantId,
            boolean platformAdmin,
            List<RoleView> roles,
            List<String> actions,
            List<String> menus,
            List<String> buttons,
            Map<String, ScopeView> scopes) {}

    public record RoleView(String id, String slug, String nameKey) {}

    public record ScopeView(String kind, boolean self, List<String> ids) {
        public ScopeView {
            ids = List.copyOf(ids);
        }
    }
}
