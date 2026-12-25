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
package com.lightningpom.core.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PermissionContextTest {

    private static final TenantId TENANT = TenantId.STANDALONE;

    @AfterEach
    void clear() {
        PermissionContext.clear();
    }

    @Test
    void theRequestSnapshotIsTheOnlyActionSourceWhenItIsSet() {
        Principal caller = new Principal("user-1", TENANT, Set.of(Role.OBSERVER));
        PermissionSnapshot snapshot = new PermissionSnapshot(
                Set.of(Action.READ_AGENTS),
                Set.of("agents"),
                Set.of(),
                Map.of(),
                false,
                List.of(new RoleRef(UUID.randomUUID(), "observer", "role.observer")));
        PermissionContext.set(snapshot);

        assertDoesNotThrow(() -> RoleBasedAuthorizer.require(caller, Action.READ_AGENTS, TENANT));
        assertThrows(
                AuthorizationException.class,
                () -> RoleBasedAuthorizer.require(caller, Action.MANAGE_MEMBERSHIP, TENANT));
    }

    /**
     * Nothing bound means refusal. The implicit "no context, use the enum role table" default is gone;
     * only the named permit below keeps the legacy path reachable.
     */
    @Test
    @StrictPermissionContext
    void anUnboundContextIsRefusedRatherThanFallingBackToWholeTenantGrants() {
        Principal observer = new Principal("user-1", TENANT, Set.of(Role.OBSERVER));
        AuthorizationException refused = assertThrows(
                AuthorizationException.class, () -> RoleBasedAuthorizer.require(observer, Action.READ_AGENTS, TENANT));
        assertTrue(refused.getMessage().contains("no permission context"));
    }

    /** The one sanctioned fallback: a named background entry keeps its enum-role grants, visibly. */
    @Test
    void aNamedLegacyPermitKeepsTheEnumRoleGrantsAndNothingMore() {
        Principal observer = new Principal("user-1", TENANT, Set.of(Role.OBSERVER));
        assertDoesNotThrow(() -> PermissionContext.legacyEntry(
                "test.observer-read", () -> RoleBasedAuthorizer.require(observer, Action.READ_AGENTS, TENANT)));
        assertThrows(
                AuthorizationException.class,
                () -> PermissionContext.legacyEntry(
                        "test.observer-write",
                        () -> RoleBasedAuthorizer.require(observer, Action.MANAGE_MEMBERSHIP, TENANT)));
    }

    /** A bound-but-unusable context is refused with its own reason, never as a whole-tenant grant. */
    @Test
    void anInvalidBindingIsRefusedWithItsDetail() {
        Principal observer = new Principal("user-1", TENANT, Set.of(Role.OBSERVER));
        AuthorizationException refused = assertThrows(
                AuthorizationException.class,
                () -> PermissionContext.invalidEntry(
                        "token snapshot could not be resolved",
                        () -> RoleBasedAuthorizer.require(observer, Action.READ_AGENTS, TENANT)));
        assertTrue(refused.getMessage().contains("could not be resolved"));
    }

    @Test
    void rowScopesFilterTheRowsADirectReadMaySee() {
        Principal caller = new Principal("user-1", TENANT, Set.of(Role.OPERATOR));
        UUID own = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        PermissionContext.set(new PermissionSnapshot(
                Set.of(Action.READ_SCRIPTS),
                Set.of("scripts"),
                Set.of(),
                Map.of(ResourceType.SCRIPT, new ResolvedScope(false, true, Set.of(other))),
                false,
                List.of()));

        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_SCRIPTS, ResourceType.SCRIPT);
        assertTrue(scope.allows(own, "user-1", "user-1"));
        assertTrue(scope.allows(other, "somebody-else", "user-1"));
        assertFalse(scope.allows(UUID.randomUUID(), "somebody-else", "user-1"));
        assertDoesNotThrow(
                () -> RoleBasedAuthorizer.requireRow(caller, Action.READ_SCRIPTS, ResourceType.SCRIPT, own, "user-1"));
        assertThrows(
                RowScopeDeniedException.class,
                () -> RoleBasedAuthorizer.requireRow(
                        caller, Action.READ_SCRIPTS, ResourceType.SCRIPT, UUID.randomUUID(), "somebody-else"));
    }

    @Test
    void theTenantCheckIsIndependentOfTheSnapshot() {
        Principal caller = new Principal("user-1", TENANT, Set.of(Role.OWNER));
        PermissionContext.set(new PermissionSnapshot(
                Set.of(Action.READ_AGENTS),
                Set.of("agents"),
                Set.of(),
                Map.of(),
                false,
                List.of(new RoleRef(UUID.randomUUID(), "owner", "role.owner"))));
        assertThrows(
                AuthorizationException.class,
                () -> RoleBasedAuthorizer.require(caller, Action.READ_AGENTS, new TenantId(UUID.randomUUID())));
    }

    @Test
    void aCapturedSnapshotTravelsToTheThreadThatRunsTheWork() throws Exception {
        Principal observer = new Principal("user-1", TENANT, Set.of(Role.OWNER));
        PermissionContext.set(
                new PermissionSnapshot(Set.of(Action.READ_AGENTS), Set.of(), Set.of(), Map.of(), false, List.of()));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable captured = PermissionContext.capture(() -> {
            try {
                assertDoesNotThrow(() -> RoleBasedAuthorizer.require(observer, Action.READ_AGENTS, TENANT));
                assertThrows(
                        AuthorizationException.class,
                        () -> RoleBasedAuthorizer.require(observer, Action.MANAGE_MEMBERSHIP, TENANT));
            } catch (Throwable t) {
                failure.set(t);
            }
        });

        runOnAnotherThread(captured);

        if (failure.get() != null) {
            throw new AssertionError("the worker did not see the captured snapshot", failure.get());
        }
    }

    /**
     * Nothing captured means nothing crosses the boundary: the worker meets the same refusal a request
     * would, rather than inheriting a whole-tenant scope from whatever thread it landed on.
     */
    @Test
    @StrictPermissionContext
    void nothingCapturedMeansNothingCrossesTheThreadBoundary() throws Exception {
        Principal observer = new Principal("user-1", TENANT, Set.of(Role.OBSERVER));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable captured = PermissionContext.capture(() -> {
            try {
                RoleBasedAuthorizer.require(observer, Action.READ_AGENTS, TENANT);
            } catch (Throwable t) {
                failure.set(t);
            }
        });

        runOnAnotherThread(captured);

        assertTrue(
                failure.get() instanceof AuthorizationException,
                "the worker refused instead of inheriting a whole-tenant scope: " + failure.get());
    }

    private static void runOnAnotherThread(Runnable work) throws InterruptedException {
        Thread worker = Thread.ofPlatform().name("permission-capture-test").unstarted(work);
        worker.start();
        worker.join();
    }
}
