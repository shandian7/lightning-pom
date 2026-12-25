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
package com.lightningpom.asset.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceHealth;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The runtime mirror is read in the caller's own tenant.
 *
 * <p>The tenant a request may read in is a fact about the caller, not about the row that happens to sit next
 * to it, so the derivation lives in the use case: a mirror written by another tenant is not this caller's
 * mirror, whatever the definition row next to it says.
 */
class ReadServiceRuntimeUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final TenantId ELSEWHERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f3"));
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal NOBODY = new Principal("nobody-1", TENANT, Set.of());
    private static final Instant NOW = Instant.parse("2026-12-03T09:00:00Z");

    private final Runtimes runtimes = new Runtimes();

    @Test
    void theMirrorIsReadInTheCallersOwnTenant() {
        UUID serviceId = UUID.randomUUID();
        runtimes.rows.put(serviceId, runtime(TENANT, serviceId));

        ServiceRuntime runtime = new ReadServiceRuntimeUseCase(runtimes).read(OWNER, serviceId);

        assertEquals(TENANT, runtime.tenant());
        assertEquals(serviceId, runtime.serviceId());
    }

    @Test
    void anotherTenantsMirrorIsNotThisCallers() {
        UUID serviceId = UUID.randomUUID();
        runtimes.rows.put(serviceId, runtime(ELSEWHERE, serviceId));

        assertNull(
                new ReadServiceRuntimeUseCase(runtimes).read(OWNER, serviceId),
                "the read is in the caller's tenant, so another tenant's row is not found");
    }

    @Test
    void aServiceThatNeverReportedHasNoMirrorAndThatIsAnOrdinaryAnswer() {
        assertNull(new ReadServiceRuntimeUseCase(runtimes).read(OWNER, UUID.randomUUID()));
    }

    @Test
    void aCallerWithoutTheGrantIsRefused() {
        UUID serviceId = UUID.randomUUID();
        runtimes.rows.put(serviceId, runtime(TENANT, serviceId));

        assertThrows(
                AuthorizationException.class, () -> new ReadServiceRuntimeUseCase(runtimes).read(NOBODY, serviceId));
    }

    private static ServiceRuntime runtime(TenantId tenant, UUID serviceId) {
        return new ServiceRuntime(
                tenant,
                serviceId,
                UUID.randomUUID(),
                ServiceDesiredState.RUNNING,
                ServiceActualState.RUNNING,
                42L,
                0,
                0,
                List.of(),
                null,
                NOW,
                1,
                ServiceHealth.HEALTHY,
                null);
    }

    private static final class Runtimes implements ServiceRuntimeStore {

        private final Map<UUID, ServiceRuntime> rows = new LinkedHashMap<>();

        @Override
        public Optional<ServiceRuntime> find(TenantId tenant, UUID serviceId) {
            return Optional.ofNullable(rows.get(serviceId))
                    .filter(runtime -> runtime.tenant().equals(tenant));
        }

        @Override
        public List<ServiceRuntime> list(TenantId tenant) {
            return rows.values().stream()
                    .filter(runtime -> runtime.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public void upsert(ServiceRuntime runtime) {
            rows.put(runtime.serviceId(), runtime);
        }

        @Override
        public boolean delete(TenantId tenant, UUID serviceId) {
            return rows.remove(serviceId) != null;
        }
    }
}
