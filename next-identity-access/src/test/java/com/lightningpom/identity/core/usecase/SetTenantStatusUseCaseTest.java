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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SetTenantStatusUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID ADMIN = UUID.randomUUID();
    private static final Principal CALLER = new Principal(ADMIN.toString(), TENANT, Set.of(Role.OWNER));
    private static final Instant NOW = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void suspensionClosesTenantTerminalsAfterTheStatusTransaction() {
        Tenants tenants = new Tenants();
        RecordingAudit audit = new RecordingAudit();
        Terminals terminals = new Terminals();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        java.util.List<String> agentCalls = new java.util.ArrayList<>();
        SetTenantStatusUseCase useCase = new SetTenantStatusUseCase(
                tenants,
                audit,
                NoTransactionUnitOfWork.INSTANCE,
                new Admins(),
                terminals,
                sessions,
                (tenant, reason) -> agentCalls.add(tenant + " " + reason));

        useCase.set(CALLER, TENANT, "SUSPENDED", NOW);

        assertEquals(TenantStatus.SUSPENDED, tenants.status);
        assertEquals(TENANT, terminals.tenant);
        assertEquals("tenant_suspended", terminals.reason);
        assertEquals(1, audit.events.size());
        assertTrue(sessions.calls.contains("revokeTenant " + TENANT));
        assertTrue(agentCalls.contains(TENANT + " tenant_suspended"));
    }

    @Test
    void restoringATenantDoesNotCloseTerminals() {
        Tenants tenants = new Tenants();
        Terminals terminals = new Terminals();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        SetTenantStatusUseCase useCase = new SetTenantStatusUseCase(
                tenants,
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE,
                new Admins(),
                terminals,
                sessions,
                (tenant, reason) -> {});

        useCase.set(CALLER, TENANT, "ACTIVE", NOW);

        assertEquals(TenantStatus.ACTIVE, tenants.status);
        assertTrue(terminals.tenant == null);
        assertTrue(sessions.calls.isEmpty());
    }

    private static final class Tenants implements TenantStore {
        private TenantStatus status = TenantStatus.ACTIVE;

        @Override
        public void create(TenantId tenant, String displayName, Instant at) {}

        @Override
        public Optional<String> displayNameOf(TenantId tenant) {
            return Optional.of("tenant");
        }

        @Override
        public List<TenantRecord> listAll() {
            return List.of();
        }

        @Override
        public TenantStatus statusOf(TenantId tenant) {
            return status;
        }

        @Override
        public void setStatus(TenantId tenant, TenantStatus status) {
            this.status = status;
        }
    }

    private static final class Admins implements PlatformAdminStore {
        @Override
        public boolean exists(UUID userId) {
            return ADMIN.equals(userId);
        }

        @Override
        public List<UUID> list() {
            return List.of(ADMIN);
        }

        @Override
        public void grant(UUID userId, String actor, Instant now) {}

        @Override
        public void revokeUnlessLast(UUID userId) {}
    }

    private static final class Terminals implements TerminalSessionCloser {
        private TenantId tenant;
        private String reason;

        @Override
        public void closeAll(TenantId tenant, UUID assetId, String reason) {}

        @Override
        public void closeTenant(TenantId tenant, String reason) {
            this.tenant = tenant;
            this.reason = reason;
        }
    }
}
