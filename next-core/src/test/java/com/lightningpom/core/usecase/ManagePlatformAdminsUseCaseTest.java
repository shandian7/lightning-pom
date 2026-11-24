package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.LastPlatformAdminException;
import com.lightningpom.core.security.PlatformAdminAlreadyExistsException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class ManagePlatformAdminsUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-15T00:00:00Z");
    private static final UUID ADMIN = UUID.randomUUID();
    private static final Principal CALLER = new Principal(ADMIN.toString(), TenantId.STANDALONE, Set.of(Role.OWNER));

    private final Store store = new Store();
    private final Audit audit = new Audit();
    private final ManagePlatformAdminsUseCase useCase = new ManagePlatformAdminsUseCase(store, audit, new Direct());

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
