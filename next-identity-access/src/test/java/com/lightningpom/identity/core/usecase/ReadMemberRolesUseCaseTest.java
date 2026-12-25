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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.RowScopeDeniedException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ReadMemberRolesUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID SELF = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final UUID ROLE = UUID.randomUUID();
    private static final Principal CALLER = new Principal(SELF.toString(), TENANT, Set.of(Role.OWNER));

    private final StubUserStore users = new StubUserStore();
    private final Roles roles = new Roles();
    private final ReadMemberRolesUseCase useCase = new ReadMemberRolesUseCase(roles, users);

    @AfterEach
    void clear() {
        PermissionContext.clear();
    }

    @Test
    void selfScopeReadsOnlyTheCallersOwnRoles() {
        users.add("self", "hash");
        users.grant(SELF, TENANT, Set.of(Role.OWNER));
        PermissionContext.set(snapshot(ResolvedScope.empty().withSelf()));

        assertEquals(List.of(ROLE), useCase.list(CALLER, SELF));
        assertEquals(1, roles.reads);
    }

    @Test
    void selfScopeRefusesAnotherMembershipBeforeReadingIt() {
        users.add("other", "hash");
        users.grant(OTHER, TENANT, Set.of(Role.OBSERVER));
        PermissionContext.set(snapshot(ResolvedScope.empty().withSelf()));

        assertThrows(RowScopeDeniedException.class, () -> useCase.list(CALLER, OTHER));
        assertEquals(0, roles.reads);
    }

    private static PermissionSnapshot snapshot(ResolvedScope membershipScope) {
        return new PermissionSnapshot(
                Set.of(Action.READ_MEMBERSHIP),
                Set.of(),
                Set.of(),
                Map.of(ResourceType.MEMBERSHIP, membershipScope),
                false,
                List.of());
    }

    private static final class Roles implements RoleStore {
        private int reads;

        @Override
        public List<com.lightningpom.core.security.RoleDefinition> list(TenantId tenant) {
            reads++;
            return List.of();
        }

        @Override
        public List<UUID> memberRoleIds(TenantId tenant, UUID userId) {
            reads++;
            return List.of(ROLE);
        }
    }
}
