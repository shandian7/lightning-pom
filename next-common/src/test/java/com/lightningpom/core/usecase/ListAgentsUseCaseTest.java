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
package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The fleet list, asked the two questions the HTTP layer cannot ask it.
 *
 * <p>Measured first, then written: deleting {@code ListAgentsUseCase}'s own permission check left the whole
 * standalone build green on a strict {@code clean verify} — no ignored failures — and the cluster build too.
 * That is not a hole in the check the way the command check had one; over HTTP it genuinely cannot
 * fire, because all three roles hold {@code READ_AGENTS} and {@code AgentController} always passes
 * {@code caller.tenant()}. It is an unfired fuse, and an unfired fuse is only insurance if somebody has
 * proved it fires when the conditions do arrive. Those conditions are one grant change or one controller
 * change away, and neither would be noticed today.
 *
 * <p>So this class asks the use case directly, with a tenant the caller does not stand in — the only shape
 * that reaches the refusal — and records whether the store was consulted, because "denied" and "denied
 * before handing out the list" are different promises.
 */
class ListAgentsUseCaseTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-04T09:00:00Z");

    private final RecordingStore store = new RecordingStore();
    private final ListAgentsUseCase useCase = new ListAgentsUseCase(store);
    private final TenantId home = TenantId.STANDALONE;

    /**
     * The refusal here comes from the tenant half of {@code require}, and the assertion says so: a caller who
     * holds {@code READ_AGENTS} but stands elsewhere is refused for being outside the tenant, which is a
     * different fact from lacking the action. Pinning the wrong phrase would leave a future message change
     * looking like a behaviour change.
     */
    @Test
    void aCrossTenantCallerIsDeniedBeforeTheStoreIsConsulted() {
        store.add(home, "edge-home");
        Principal foreign = new Principal("elsewhere-owner", new TenantId(UUID.randomUUID()), Set.of(Role.OWNER));

        AuthorizationException failure = assertThrows(
                AuthorizationException.class, () -> useCase.page(foreign, home, null, PageRequest.of(1, 20)));

        assertTrue(failure.getMessage().contains("outside tenant"), failure.getMessage());
        assertEquals(0, store.lookups, "a refusal that still read the tenant's fleet is a leak with a 403 on it");
    }

    /**
     * The tenant argument is not decoration: each caller is answered about the tenant they stand in, so the
     * list has to be scoped on the way out rather than assumed from the lookup.
     */
    @Test
    void aTenantSeesOnlyItsOwnMachines() {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        store.add(elsewhere, "edge-abroad");

        assertTrue(
                useCase.page(principal(home, Role.OWNER), home, null, PageRequest.of(1, 20))
                        .records()
                        .isEmpty(),
                "the store holds a machine, but not one belonging to the tenant asked about");
        assertEquals(
                1,
                useCase.page(principal(elsewhere, Role.OWNER), elsewhere, null, PageRequest.of(1, 20))
                        .records()
                        .size(),
                "and it is visible from the side it lives on");
    }

    /**
     * What the unfired fuse is guarding: the grant today is for all three roles, so the check passes for each
     * of them. Pinned here so a grant narrowing is a decision about this route rather than a surprise in it.
     */
    @Test
    void everyRoleThatReadsTheFleetIsAnswered() {
        store.add(home, "edge-home");

        for (Role role : Role.values()) {
            List<AgentRecord> fleet = useCase.page(principal(home, role), home, null, PageRequest.of(1, 20))
                    .records();
            assertEquals(1, fleet.size(), role.name());
            assertEquals("edge-home", fleet.getFirst().name(), role.name());
        }
    }

    private static Principal principal(TenantId tenant, Role role) {
        return new Principal("u-" + role, tenant, Set.of(role));
    }

    /** Remembers how many tenant-scoped lists it was asked for, so ordering can be asserted, not assumed. */
    private static final class RecordingStore implements AgentStore {

        private final List<AgentRecord> records = new ArrayList<>();
        private int lookups;

        void add(TenantId tenant, String name) {
            records.add(new AgentRecord(
                    AgentId.random(), tenant, name, "key-of-" + name, "1.0.0", BASE_INSTANT, BASE_INSTANT, null));
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            lookups++;
            return records.stream()
                    .filter(record -> record.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void save(AgentRecord agent) {
            throw new UnsupportedOperationException("this read never writes");
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("listing does not look one up");
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            throw new UnsupportedOperationException("listing does not look one up");
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
            throw new UnsupportedOperationException("listing does not touch liveness");
        }

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException("listing does not revoke");
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("listing does not advertise");
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("listing does not advertise");
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            throw new UnsupportedOperationException("listing does not authenticate");
        }
    }
}
