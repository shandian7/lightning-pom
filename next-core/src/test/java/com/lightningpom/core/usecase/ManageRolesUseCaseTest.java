package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceDirectory;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleEscalationException;
import com.lightningpom.core.security.RoleStore;
import com.lightningpom.core.security.RoleValidationException;
import com.lightningpom.core.security.RoleWriteStore;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.core.security.ScopeKind;
import com.lightningpom.core.security.ScopeSpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ManageRolesUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-15T00:00:00Z");
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));

    private final Store store = new Store();
    private final Audit audit = new Audit();
    private final Sessions sessions = new Sessions();
    private final ManageRolesUseCase useCase = new ManageRolesUseCase(store, store, audit, new Direct(), sessions);

    @BeforeEach
    void grantEverything() {
        PermissionContext.set(allActions());
    }

    @AfterEach
    void clear() {
        PermissionContext.clear();
    }

    @Test
    void createUpdateDeleteAndAssignWriteAndEvictMembers() {
        RoleDefinition created = useCase.create(
                OWNER,
                "release",
                "role.release",
                Set.of(Action.READ_BUILDS),
                Set.of("builds"),
                Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                NOW);
        assertEquals("release", created.slug());
        assertEquals("rbac.role.create", audit.events.getFirst().action());

        store.members.put(created.id(), List.of(UUID.randomUUID(), UUID.randomUUID()));
        RoleDefinition updated = useCase.update(
                OWNER,
                created.id(),
                0,
                "role.release-v2",
                Set.of(Action.READ_BUILDS, Action.MANAGE_BUILDS),
                Set.of("builds", "me"),
                Map.of(ResourceType.BUILD_CONFIG, ScopeSpec.tenantWide()),
                NOW);
        assertEquals(1, updated.version());
        assertEquals("rbac.role.update", audit.events.get(1).action());
        assertEquals(2, sessions.evicted);

        useCase.delete(OWNER, created.id(), NOW);
        assertEquals("rbac.role.delete", audit.events.get(2).action());
        assertTrue(store.roles.isEmpty());

        RoleDefinition assignable = useCase.create(
                OWNER,
                "reader",
                "role.reader",
                Set.of(Action.READ_AGENTS),
                Set.of("agents"),
                Map.of(ResourceType.AGENT, ScopeSpec.tenantWide()),
                NOW);
        UUID user = UUID.randomUUID();
        useCase.assignMember(OWNER, user, List.of(assignable.id()), NOW);
        assertEquals("rbac.member.roles", audit.events.get(4).action());
        assertEquals(5, sessions.evicted);
    }

    @Test
    void aRoleCannotGrantMoreThanItsActorHolds() {
        PermissionContext.set(new PermissionSnapshot(
                Set.of(Action.MANAGE_MEMBERSHIP, Action.READ_AGENTS),
                Set.of("agents"),
                Set.of(),
                Map.of(ResourceType.AGENT, ResolvedScope.all()),
                false,
                List.of()));
        assertThrows(
                RoleEscalationException.class,
                () -> useCase.create(
                        OWNER,
                        "too-big",
                        "role.too-big",
                        Set.of(Action.REVOKE_AGENT),
                        Set.of("agents"),
                        Map.of(ResourceType.AGENT, ScopeSpec.tenantWide()),
                        NOW));
        assertTrue(store.roles.isEmpty());
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aCustomScopeMayNotNameRowsOutsideTheTenant() {
        ResourceDirectory directory = (tenant, type, ids) -> Set.copyOf(ids);
        ManageRolesUseCase guarded = new ManageRolesUseCase(store, store, audit, new Direct(), sessions, directory);
        RoleValidationException refused = assertThrows(
                RoleValidationException.class,
                () -> guarded.create(
                        OWNER,
                        "foreign-agent",
                        "role.foreign",
                        Set.of(Action.READ_AGENTS),
                        Set.of("agents"),
                        Map.of(ResourceType.AGENT, new ScopeSpec(ScopeKind.CUSTOM, Set.of(UUID.randomUUID()))),
                        NOW));
        assertEquals("CUSTOM_SCOPE_FOREIGN_ID", refused.code());
        assertTrue(store.roles.isEmpty());
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void assigningADynamicRoleCannotEscalateTheActor() {
        UUID roleId = UUID.randomUUID();
        store.roles.put(
                roleId,
                new RoleDefinition(
                        roleId,
                        TENANT,
                        "owner-like",
                        "role.owner-like",
                        false,
                        0,
                        Set.of(Action.REVOKE_AGENT),
                        Set.of("agents"),
                        Map.of(ResourceType.AGENT, ScopeSpec.tenantWide())));
        PermissionContext.set(new PermissionSnapshot(
                Set.of(Action.MANAGE_MEMBERSHIP, Action.READ_AGENTS),
                Set.of("agents"),
                Set.of(),
                Map.of(ResourceType.AGENT, ResolvedScope.all(), ResourceType.MEMBERSHIP, ResolvedScope.all()),
                false,
                List.of()));

        assertThrows(
                RoleEscalationException.class,
                () -> useCase.assignMember(OWNER, UUID.randomUUID(), List.of(roleId), NOW));
        assertTrue(store.members.isEmpty());
    }

    @Test
    void assigningRolesRespectsTheMembershipRowScope() {
        PermissionContext.set(new PermissionSnapshot(
                Set.of(Action.MANAGE_MEMBERSHIP),
                Set.of(),
                Set.of(),
                Map.of(ResourceType.MEMBERSHIP, ResolvedScope.empty().withSelf()),
                false,
                List.of()));

        assertThrows(
                RowScopeDeniedException.class, () -> useCase.assignMember(OWNER, UUID.randomUUID(), List.of(), NOW));
    }

    @Test
    void duplicateRoleIdsAreAssignedAsOneSet() {
        RoleDefinition role = useCase.create(
                OWNER,
                "reader",
                "role.reader",
                Set.of(Action.READ_AGENTS),
                Set.of("agents"),
                Map.of(ResourceType.AGENT, ScopeSpec.tenantWide()),
                NOW);
        UUID user = UUID.randomUUID();

        useCase.assignMember(OWNER, user, List.of(role.id(), role.id()), NOW);

        assertEquals(List.of(role.id()), store.members.get(user));
    }

    @Test
    void invalidScopesAndMenusAreRefusedBeforeTheStore() {
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(
                        OWNER,
                        "self-agent",
                        "role.self",
                        Set.of(Action.READ_AGENTS),
                        Set.of("agents"),
                        Map.of(ResourceType.AGENT, ScopeSpec.selfOnly()),
                        NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(
                        OWNER,
                        "bad-menu",
                        "role.menu",
                        Set.of(Action.READ_AGENTS),
                        Set.of("nope"),
                        Map.of(ResourceType.AGENT, ScopeSpec.tenantWide()),
                        NOW));
        assertTrue(store.roles.isEmpty());
    }

    private static PermissionSnapshot allActions() {
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(Set.of(Action.values()), Set.of(), Set.of(), scopes, false, List.of());
    }

    private static final class Direct implements UnitOfWork {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    }

    private static final class Audit implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    private static final class Sessions implements SessionRegistry {
        private int evicted;

        @Override
        public void register(UUID id, UUID userId, TenantId tenant, String digest, Instant now) {}

        @Override
        public boolean isLive(String digest) {
            return true;
        }

        @Override
        public void touch(String digest, Instant now) {}

        @Override
        public void move(String digest, TenantId tenant, Instant now) {}

        @Override
        public void remove(String digest) {}

        @Override
        public int removeInTenant(UUID sessionId, TenantId tenant) {
            return 0;
        }

        @Override
        public int revokeAll(UUID userId) {
            return 0;
        }

        @Override
        public int revokeAllExcept(UUID userId, String digest) {
            return 0;
        }

        @Override
        public int revokeInTenant(UUID userId, TenantId tenant) {
            evicted++;
            return 1;
        }

        @Override
        public int revokeTenant(TenantId tenant) {
            evicted++;
            return 1;
        }

        @Override
        public List<Session> listInTenant(TenantId tenant, Instant activeSince) {
            return List.of();
        }

        @Override
        public int deleteStale(Instant before) {
            return 0;
        }
    }

    private static final class Store implements RoleWriteStore, RoleStore {
        private final Map<UUID, RoleDefinition> roles = new HashMap<>();
        private final Map<UUID, List<UUID>> members = new HashMap<>();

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
            RoleDefinition role =
                    new RoleDefinition(UUID.randomUUID(), tenant, slug, nameKey, false, 0, actions, menus, scopes);
            roles.put(role.id(), role);
            return role;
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
            RoleDefinition old = roles.get(roleId);
            RoleDefinition role = new RoleDefinition(
                    roleId, tenant, old.slug(), nameKey, old.builtin(), old.version() + 1, actions, menus, scopes);
            roles.put(roleId, role);
            return role;
        }

        @Override
        public void delete(TenantId tenant, UUID roleId) {
            roles.remove(roleId);
        }

        @Override
        public List<RoleDefinition> list(TenantId tenant) {
            return roles.values().stream()
                    .filter(role -> role.tenant().equals(tenant))
                    .sorted((left, right) -> left.slug().compareTo(right.slug()))
                    .toList();
        }

        @Override
        public void lockTenant(TenantId tenant) {}

        @Override
        public void assignMember(TenantId tenant, UUID userId, List<UUID> roleIds, Instant now) {
            members.put(userId, List.copyOf(roleIds));
        }

        @Override
        public List<UUID> memberIds(TenantId tenant, UUID roleId) {
            return List.copyOf(members.getOrDefault(roleId, List.of()));
        }
    }
}
