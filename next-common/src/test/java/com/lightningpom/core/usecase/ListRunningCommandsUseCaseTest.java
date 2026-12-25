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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The bounded half of the command mirror read: an id and a page, with the same ceiling the other lists use.
 *
 * <p>Before this the use case accepted any positive number, while every other list endpoint had a bound. The
 * tests pin both ends of the interval: below one and above the maximum are refused without touching the store,
 * and the maximum itself is passed through as asked rather than silently clamped.
 */
class ListRunningCommandsUseCaseTest {

    private final TenantId tenant = TenantId.STANDALONE;
    private final AgentId agent = AgentId.random();
    private final RecordingCommands running = new RecordingCommands();
    private final ListRunningCommandsUseCase useCase = new ListRunningCommandsUseCase(running, new UnknownAgents());

    @Test
    void aLimitBelowOneIsRefusedWithoutReadingTheMirror() {
        for (int bad : new int[] {0, -1}) {
            IllegalArgumentException refused = assertThrows(
                    IllegalArgumentException.class, () -> useCase.list(principal(Role.OWNER), tenant, agent, bad));
            assertEquals(
                    "limit must be between 1 and " + ListRunningCommandsUseCase.MAX_PAGE + ", got " + bad,
                    refused.getMessage());
        }
        assertEquals(0, running.lastLimit, "a refused page must not reach the mirror");
    }

    @Test
    void thePageCeilingIsRefusedAndTheCeilingItselfIsAUsablePage() {
        int ceiling = ListRunningCommandsUseCase.MAX_PAGE;

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class, () -> useCase.list(principal(Role.OWNER), tenant, agent, ceiling + 1));
        assertEquals("limit must be between 1 and " + ceiling + ", got " + (ceiling + 1), refused.getMessage());
        assertEquals(0, running.lastLimit, "an over-wide page must not reach the mirror either");

        ListRunningCommandsUseCase.Mirror mirror = useCase.list(principal(Role.OWNER), tenant, agent, ceiling);
        assertEquals(ceiling, running.lastLimit, "the ceiling is a page size, not a clamp: it reaches the mirror");
        assertTrue(mirror.commands().isEmpty());
        assertFalse(mirror.runningCommandsAdvertised());
    }

    private Principal principal(Role role) {
        return new Principal(UUID.randomUUID().toString(), tenant, Set.of(role));
    }

    private static final class RecordingCommands implements RunningCommandStore {

        int lastLimit;

        @Override
        public void report(TenantId tenant, AgentId agent, List<String> commandIds, Instant at) {
            throw new UnsupportedOperationException("the read never reports");
        }

        @Override
        public List<Running> list(TenantId tenant, AgentId agent, int limit) {
            lastLimit = limit;
            return List.of();
        }

        @Override
        public int collect(Instant now, Duration keep) {
            return 0;
        }
    }

    private static final class UnknownAgents implements AgentStore {

        @Override
        public void save(AgentRecord agent) {
            throw new UnsupportedOperationException("the read never enrolls");
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return Optional.empty();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {
            throw new UnsupportedOperationException("the read never marks activity");
        }

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException("the read never revokes");
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException("the read never advertises");
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }
}
