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

    @Test
    void anEmptyContextFallsBackToTheLegacyRolesForSystemAndTestEntries() {
        Principal observer = new Principal("user-1", TENANT, Set.of(Role.OBSERVER));
        assertDoesNotThrow(() -> RoleBasedAuthorizer.require(observer, Action.READ_AGENTS, TENANT));
        assertThrows(
                AuthorizationException.class,
                () -> RoleBasedAuthorizer.require(observer, Action.MANAGE_MEMBERSHIP, TENANT));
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
}
