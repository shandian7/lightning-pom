package com.lightningpom.identity.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.LastPlatformAdminException;
import com.lightningpom.core.security.PlatformAdminAlreadyExistsException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ManagePlatformAdminsUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-15T00:00:00Z");
    private static final UUID ADMIN = UUID.randomUUID();
    private static final Principal CALLER = new Principal(ADMIN.toString(), TenantId.STANDALONE, Set.of(Role.OWNER));

    private final Store store = new Store();
    private final RecordingAudit audit = new RecordingAudit();
    private final ManagePlatformAdminsUseCase useCase =
            new ManagePlatformAdminsUseCase(store, audit, NoTransactionUnitOfWork.INSTANCE);

    @Test
    void anAdministratorListsGrantsAndRevokes() {
        store.ids.add(ADMIN);
        store.users.add(ADMIN);
        UUID next = UUID.randomUUID();
        store.users.add(next);

        assertEquals(List.of(ADMIN), useCase.list(CALLER));
        useCase.grant(CALLER, next, NOW);
        assertEquals(2, store.ids.size());
        assertEquals(
                List.of("platform.admin.grant"),
                audit.events.stream().map(AuditEvent::action).toList());
        useCase.revoke(CALLER, next, NOW);
        assertEquals(1, store.ids.size());
        assertEquals("platform.admin.revoke", audit.events.get(1).action());
    }

    @Test
    void nonAdminsCannotReadOrWriteAndTheLastAdminStays() {
        assertThrows(AuthorizationException.class, () -> useCase.list(CALLER));

        store.ids.add(ADMIN);
        store.users.add(ADMIN);
        assertThrows(LastPlatformAdminException.class, () -> useCase.revoke(CALLER, ADMIN, NOW));
        UUID unknown = UUID.randomUUID();
        assertThrows(PlatformAdminUserNotFoundException.class, () -> useCase.revoke(CALLER, unknown, NOW));
        assertThrows(PlatformAdminAlreadyExistsException.class, () -> useCase.grant(CALLER, ADMIN, NOW));
    }

    private static final class Store implements PlatformAdminStore {
        private final Set<UUID> ids = new LinkedHashSet<>();
        private final Set<UUID> users = new LinkedHashSet<>();

        @Override
        public boolean exists(UUID userId) {
            return ids.contains(userId);
        }

        @Override
        public List<UUID> list() {
            return List.copyOf(ids);
        }

        @Override
        public void grant(UUID userId, String actor, Instant now) {
            if (ids.contains(userId)) {
                throw new PlatformAdminAlreadyExistsException("already");
            }
            ids.add(userId);
        }

        @Override
        public void revokeUnlessLast(UUID userId) {
            if (!ids.contains(userId)) {
                throw new PlatformAdminUserNotFoundException("missing");
            }
            if (ids.size() <= 1) {
                throw new LastPlatformAdminException("last");
            }
            ids.remove(userId);
        }
    }
}
