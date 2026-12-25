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
package com.lightningpom.asset.infra.jdbc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.agent.AgentUpgradeRecord;
import com.lightningpom.asset.core.agent.AgentUpgradeStatus;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAgentUpgradeStoreTest {

    @Test
    void aRowTransitionsOnceAndListsNewestFirst(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("upgrades.db"))) {
            JdbcAgentUpgradeStore store = new JdbcAgentUpgradeStore(fixture.jdbc());
            AgentId agent = new AgentId(UUID.randomUUID());
            Instant at = Instant.parse("2026-11-18T12:00:00Z");
            AgentUpgradeRecord row = new AgentUpgradeRecord(
                    TenantId.STANDALONE,
                    "up-1",
                    agent,
                    "agent-9.9.9.tar.gz",
                    "1.0.0",
                    "9.9.9",
                    "a".repeat(64),
                    AgentUpgradeStatus.PRECHECKED,
                    "",
                    null,
                    null,
                    "owner-1",
                    at,
                    at);
            store.create(row);

            assertTrue(store.transition(
                    TenantId.STANDALONE,
                    "up-1",
                    AgentUpgradeStatus.PRECHECKED,
                    AgentUpgradeStatus.STAGED,
                    "package verified",
                    null,
                    null,
                    at.plusSeconds(1)));
            assertFalse(store.transition(
                    TenantId.STANDALONE,
                    "up-1",
                    AgentUpgradeStatus.PRECHECKED,
                    AgentUpgradeStatus.FAILED,
                    "stale writer",
                    null,
                    null,
                    at.plusSeconds(2)));

            AgentUpgradeRecord read = store.find(TenantId.STANDALONE, "up-1").orElseThrow();
            assertEquals(AgentUpgradeStatus.STAGED, read.status());
            assertEquals("package verified", read.detail());
            assertEquals(1, store.listForAgent(TenantId.STANDALONE, agent, 10).size());
            assertEquals(1, store.listRecent(TenantId.STANDALONE, 10).size());
            assertTrue(store.find(new TenantId(UUID.randomUUID()), "up-1").isEmpty());
        }
    }

    /**
     * The lease is the lock on an attempt. Two control-plane instances reading the same PRECHECKED
     * row used to both drive it - each pushing the package and each sending the apply - while the ledger
     * kept one row for two attempts.
     */
    @Test
    void onlyOneDriverHoldsTheLease(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("upgrades.db"))) {
            JdbcAgentUpgradeStore store = new JdbcAgentUpgradeStore(fixture.jdbc());
            Instant at = Instant.parse("2026-11-18T12:00:00Z");
            store.create(new AgentUpgradeRecord(
                    TenantId.STANDALONE,
                    "up-1",
                    new AgentId(UUID.randomUUID()),
                    "agent-9.9.9.tar.gz",
                    "1.0.0",
                    "9.9.9",
                    "a".repeat(64),
                    AgentUpgradeStatus.PRECHECKED,
                    "",
                    null,
                    null,
                    "owner-1",
                    at,
                    at));

            assertTrue(
                    store.claim(
                            TenantId.STANDALONE,
                            "up-1",
                            AgentUpgradeStatus.PRECHECKED,
                            "control-plane:a",
                            at,
                            at.plusSeconds(600)),
                    "the first driver takes the lease");
            assertFalse(
                    store.claim(
                            TenantId.STANDALONE,
                            "up-1",
                            AgentUpgradeStatus.PRECHECKED,
                            "control-plane:b",
                            at,
                            at.plusSeconds(600)),
                    "the second driver is refused while the lease is held");
            assertEquals(
                    "control-plane:a",
                    store.find(TenantId.STANDALONE, "up-1").orElseThrow().leaseOwner(),
                    "the holder is the one that took it");

            // An expired lease is takeable again - a driver that died must not lock the attempt forever.
            assertTrue(
                    store.claim(
                            TenantId.STANDALONE,
                            "up-1",
                            AgentUpgradeStatus.PRECHECKED,
                            "control-plane:b",
                            at.plusSeconds(601),
                            at.plusSeconds(1200)),
                    "an expired lease can be taken");

            store.release(TenantId.STANDALONE, "up-1", "control-plane:b", at.plusSeconds(602));
            assertTrue(
                    store.claim(
                            TenantId.STANDALONE,
                            "up-1",
                            AgentUpgradeStatus.PRECHECKED,
                            "control-plane:c",
                            at.plusSeconds(603),
                            at.plusSeconds(1200)),
                    "a released lease can be taken");
        }
    }

    /** The rows still applying are the ones an upgrade that never finished left behind. */
    @Test
    void theApplyingRowsAreTheOnesThatNeverFinished(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("upgrades.db"))) {
            JdbcAgentUpgradeStore store = new JdbcAgentUpgradeStore(fixture.jdbc());
            Instant at = Instant.parse("2026-11-18T12:00:00Z");
            store.create(new AgentUpgradeRecord(
                    TenantId.STANDALONE,
                    "up-1",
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
                    at,
                    at));

            assertEquals(
                    1,
                    store.listApplying(TenantId.STANDALONE, at).size(),
                    "a row last touched at the window's edge has run out of window");
            assertEquals(
                    0,
                    store.listApplying(TenantId.STANDALONE, at.minusSeconds(1)).size(),
                    "a row touched after the window is not overdue");
            assertEquals(
                    1,
                    store.listApplying(TenantId.STANDALONE, at.plusSeconds(180)).size(),
                    "a row nobody touched for the window is overdue");
        }
    }
}
