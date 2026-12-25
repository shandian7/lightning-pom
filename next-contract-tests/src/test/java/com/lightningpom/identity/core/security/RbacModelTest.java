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
package com.lightningpom.identity.core.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.MenuCatalog;
import com.lightningpom.core.security.MenuItem;
import com.lightningpom.core.security.MenuKind;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.RbacBootstrapStore;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RoleRef;
import com.lightningpom.core.security.RoleSeed;
import com.lightningpom.identity.core.usecase.RbacBootstrap;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RbacModelTest {

    @Test
    void aSnapshotAnswersActionsAndDeniesAnAbsentScope() {
        PermissionSnapshot snapshot = new PermissionSnapshot(
                Set.of(Action.READ_AGENTS),
                Set.of("agents"),
                Set.of("agents.dispatch"),
                Map.of(ResourceType.AGENT, ResolvedScope.all()),
                false,
                List.of(new RoleRef(UUID.randomUUID(), "observer", "role.observer")));

        assertTrue(snapshot.allows(Action.READ_AGENTS));
        assertFalse(snapshot.allows(Action.DISPATCH_COMMAND));
        assertTrue(snapshot.scopeOf(ResourceType.AGENT).tenantWide());
        assertTrue(snapshot.scopeOf(ResourceType.SCRIPT).none());
        assertEquals(1, snapshot.roles().size());
    }

    @Test
    void scopeMergingKeepsTenantSelfAndIds() {
        UUID id = UUID.randomUUID();
        ResolvedScope scope = ResolvedScope.empty().withSelf().withIds(Set.of(id));
        assertTrue(scope.self());
        assertEquals(Set.of(id), scope.ids());
        assertFalse(scope.tenantWide());
        assertTrue(scope.withTenantWide().tenantWide());
        assertTrue(ResolvedScope.empty().none());
    }

    @Test
    void resourceTypesSayWhichOnesCanUseSelf() {
        assertTrue(ResourceType.SCRIPT.supportsSelf());
        assertTrue(ResourceType.BUILD_CONFIG.supportsSelf());
        assertFalse(ResourceType.BUILD_RUN.supportsSelf());
        assertFalse(ResourceType.AGENT.supportsSelf());
        assertFalse(ResourceType.ASSET.supportsSelf());
    }

    @Test
    void theCatalogOffersEveryPageAndOnlyTheButtonsTheActionsAllow() {
        assertEquals(
                13,
                MenuCatalog.all().stream()
                        .filter(m -> m.kind() == MenuKind.PAGE)
                        .count());
        assertEquals(
                36,
                MenuCatalog.all().stream()
                        .filter(m -> m.kind() == MenuKind.BUTTON)
                        .count());
        Set<String> owner = MenuCatalog.menusFor(RoleBasedAuthorizer.grantsOf(Role.OWNER));
        assertTrue(owner.contains("builds.run"));
        assertTrue(owner.contains("org.roles"));
        assertTrue(owner.contains("alerts.rule.write"));
        assertTrue(owner.contains("alerts.channel.write"));
        assertTrue(owner.contains("alerts.delivery.resend"));
        assertTrue(owner.contains("registries.create"));
        assertTrue(owner.contains("pipelines.chains"));
        assertTrue(owner.contains("pipelines.grants"));
        assertTrue(owner.contains("pipelines.templates"));
        assertTrue(owner.contains("ai"));
        assertTrue(owner.contains("ai.tenant_model.write"));
        assertFalse(owner.contains("ai.provider.write"));
        // Quota stays platform-only, so no tenant role ever sees its button.
        assertFalse(owner.contains("pipelines.quota"));
        // The console's object split retired the two pages that had no object to hang on.
        assertFalse(owner.contains("enroll"));
        assertFalse(owner.contains("transfers"));
        Set<String> observer = MenuCatalog.menusFor(RoleBasedAuthorizer.grantsOf(Role.OBSERVER));
        assertFalse(observer.contains("builds.run"));
        assertTrue(observer.contains("audit"));
        assertTrue(observer.contains("alerts"));
        assertFalse(observer.contains("alerts.rule.write"));
        assertTrue(observer.contains("ai"));
        assertFalse(observer.contains("ai.tenant_model.write"));
    }

    @Test
    void aButtonWithoutAnActionIsRefusedByTheCatalogRecord() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new MenuItem("broken", MenuKind.BUTTON, "agents", null, "menu.broken", null, 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MenuItem("broken", MenuKind.PAGE, null, null, "menu.broken", null, 1));
    }

    @Test
    void theBootstrapSeedsThreeRolesAndWritesThemPerTenant() {
        Recording store = new Recording();
        RbacBootstrap bootstrap = new RbacBootstrap(store);
        TenantId tenant = TenantId.STANDALONE;
        bootstrap.run(Instant.parse("2026-11-15T00:00:00Z"));

        assertEquals(List.of(tenant), store.tenants);
        assertEquals(1, store.initialized);
        assertEquals(3, store.last.size());
        assertEquals("owner", store.last.getFirst().slug());
        assertEquals(62, store.last.getFirst().actions().size());
        assertEquals(14, store.last.getFirst().tenantScopedResources().size());
        assertEquals("observer", store.last.get(2).slug());
    }

    private static final class Recording implements RbacBootstrapStore {
        private final List<TenantId> tenants = new ArrayList<>(List.of(TenantId.STANDALONE));
        private int initialized;
        private List<RoleSeed> last = List.of();

        @Override
        public List<TenantId> tenantIds() {
            return tenants;
        }

        @Override
        public void initializeTenant(TenantId tenant, List<RoleSeed> roles, Instant now) {
            initialized++;
            last = List.copyOf(roles);
        }
    }
}
