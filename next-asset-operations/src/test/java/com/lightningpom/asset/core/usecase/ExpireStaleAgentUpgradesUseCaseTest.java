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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.agent.AgentUpgradeRecord;
import com.lightningpom.asset.core.agent.AgentUpgradeStatus;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStore;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The control plane giving up on an upgrade that never finished.
 *
 * <p>An attempt that stays applying forever reads as "in progress" to an operator whose machine is stuck,
 * so the control plane has to be the one that says the attempt failed. It does not roll the machine back:
 * from here, a version that is broken and a network that is jittering look the same.
 */
class ExpireStaleAgentUpgradesUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");
    private static final Duration WINDOW = Duration.ofSeconds(180);

    private final InMemoryUpgrades upgrades = new InMemoryUpgrades();
    private final ExpireStaleAgentUpgradesUseCase expirer =
            new ExpireStaleAgentUpgradesUseCase(upgrades, new FixedTenants());

    @Test
    void anAttemptThatRanOutOfWindowIsMarkedFailed() {
        String id = applying("up-old", NOW.minusSeconds(600));

        int expired = expirer.expire(NOW, WINDOW);

        assertEquals(1, expired, "the overdue attempt was given up on");
        AgentUpgradeRecord row = upgrades.find(TenantId.STANDALONE, id).orElseThrow();
        assertEquals(AgentUpgradeStatus.FAILED, row.status());
        assertTrue(row.detail().contains("observation window"), "the row says why: " + row.detail());
    }

    @Test
    void anAttemptStillInsideItsWindowIsLeftAlone() {
        applying("up-fresh", NOW.minusSeconds(10));

        assertEquals(0, expirer.expire(NOW, WINDOW), "a fresh attempt is not overdue");
        assertEquals(
                AgentUpgradeStatus.APPLYING,
                upgrades.find(TenantId.STANDALONE, "up-fresh").orElseThrow().status());
    }

    /**
     * The window runs on the row's own last change, so an attempt that is still being reported on - the
     * observer writes to it - is not given up on while it is moving.
     */
    @Test
    void anAttemptThatWasTouchedRecentlyIsNotOverdue() {
        applying("up-touched", NOW.minusSeconds(600));
        upgrades.touch("up-touched", NOW.minusSeconds(5));

        assertEquals(0, expirer.expire(NOW, WINDOW), "a row touched inside the window is not overdue");
    }

    private String applying(String id, Instant updatedAt) {
        upgrades.create(new AgentUpgradeRecord(
                TenantId.STANDALONE,
                id,
                new AgentId(UUID.randomUUID()),
                "agent-9.9.9.tar.gz",
                "1.0.0",
                "9.9.9",
                "a".repeat(64),
                AgentUpgradeStatus.APPLYING,
                "",
                null,
                null,
                "owner-1",
                updatedAt,
                updatedAt));
        return id;
    }

    private static final class InMemoryUpgrades implements AgentUpgradeStore {
        private final List<AgentUpgradeRecord> rows = new ArrayList<>();

        @Override
        public void create(AgentUpgradeRecord record) {
            rows.add(record);
        }

        @Override
        public boolean transition(
                TenantId tenant,
                String id,
                AgentUpgradeStatus expected,
                AgentUpgradeStatus next,
                String detail,
                String leaseOwner,
                Instant leaseExpiresAt,
                Instant now) {
            for (int index = 0; index < rows.size(); index++) {
                AgentUpgradeRecord row = rows.get(index);
                if (row.id().equals(id) && row.tenant().equals(tenant) && row.status() == expected) {
                    rows.set(index, with(row, next, detail, now));
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean claim(
                TenantId tenant, String id, AgentUpgradeStatus expected, String owner, Instant now, Instant until) {
            return false;
        }

        @Override
        public void release(TenantId tenant, String id, String owner, Instant now) {
            // not used here
        }

        @Override
        public Optional<AgentUpgradeRecord> find(TenantId tenant, String id) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.id().equals(id))
                    .findFirst();
        }

        @Override
        public List<AgentUpgradeRecord> listForAgent(TenantId tenant, AgentId agentId, int limit) {
            return List.of();
        }

        @Override
        public List<AgentUpgradeRecord> listRecent(TenantId tenant, int limit) {
            return List.of();
        }

        @Override
        public List<AgentUpgradeRecord> listApplying(TenantId tenant, Instant olderThan) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant)
                            && row.status() == AgentUpgradeStatus.APPLYING
                            && !row.updatedAt().isAfter(olderThan))
                    .toList();
        }

        void touch(String id, Instant when) {
            for (int index = 0; index < rows.size(); index++) {
                AgentUpgradeRecord row = rows.get(index);
                if (row.id().equals(id)) {
                    rows.set(index, with(row, row.status(), row.detail(), when));
                }
            }
        }

        private static AgentUpgradeRecord with(
                AgentUpgradeRecord row, AgentUpgradeStatus status, String detail, Instant now) {
            return new AgentUpgradeRecord(
                    row.tenant(),
                    row.id(),
                    row.agentId(),
                    row.packageName(),
                    row.fromVersion(),
                    row.toVersion(),
                    row.packageSha256(),
                    status,
                    detail,
                    row.leaseOwner(),
                    row.leaseExpiresAt(),
                    row.createdBy(),
                    row.createdAt(),
                    now);
        }
    }

    private static final class FixedTenants implements TenantStore {
        @Override
        public void create(TenantId tenant, String displayName, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<String> displayNameOf(TenantId tenant) {
            return Optional.empty();
        }
    }
}
