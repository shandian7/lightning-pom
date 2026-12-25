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
package com.lightningpom.platform.infra.jdbc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentAlreadyEnrolledException;
import com.lightningpom.core.agent.AgentNameAlreadyTakenException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAgentStoreTest {

    private final Instant enrolled = Instant.parse("2026-11-01T08:00:00Z");

    @Test
    void enrolledAgentRoundTrips(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId id = new AgentId(UUID.randomUUID());
            store.save(record(id, "web-01", enrolled));

            AgentRecord read = store.findById(TenantId.STANDALONE, id).orElseThrow();
            assertEquals("web-01", read.name());
            assertEquals("302a0607", read.publicKey());
            assertEquals(enrolled, read.lastSeenAt());
            assertFalse(read.isRevoked());
        }
    }

    @Test
    void oneNamePerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            store.save(record(new AgentId(UUID.randomUUID()), "web-01", enrolled));

            assertThrows(
                    AgentNameAlreadyTakenException.class,
                    () -> store.save(record(
                            new AgentId(UUID.randomUUID()), TenantId.STANDALONE, "web-01", "302a0611", enrolled)));

            // A different tenant may reuse the name; the uniqueness is per tenant.
            TenantId other = new TenantId(UUID.randomUUID());
            store.save(new AgentRecord(
                    new AgentId(UUID.randomUUID()), other, "web-01", "302a0699", "1.0.0", enrolled, enrolled, null));
            assertEquals(1, store.list(TenantId.STANDALONE).size());
            assertEquals(1, store.list(other).size());
        }
    }

    /**
     * Identity is resolved from the key before any tenant context exists, so one key cannot name two
     * agents even in different tenants.
     */
    @Test
    void onePublicKeyCannotBelongToTwoAgents(@TempDir Path dir) {
        TenantId other = new TenantId(UUID.randomUUID());
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            store.save(record(new AgentId(UUID.randomUUID()), TenantId.STANDALONE, "web-07", "302a0700", enrolled));

            // The named answer, not the database's: a machine that re-installs with a fresh code and the same
            // key pair has to be told to revoke the old agent, and an HTTP caller cannot be sent a SQLException.
            assertThrows(
                    AgentAlreadyEnrolledException.class,
                    () -> store.save(record(new AgentId(UUID.randomUUID()), other, "web-08", "302a0700", enrolled)));
        }
    }

    @Test
    void publicKeyIsCanonicalizedOnWriteAndLookup(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("canonical-key.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId id = new AgentId(UUID.randomUUID());
            store.save(record(id, TenantId.STANDALONE, "web-canonical", "302A0700", enrolled));

            assertEquals(
                    "302a0700",
                    store.findById(TenantId.STANDALONE, id).orElseThrow().publicKey());
            assertEquals(id, store.findByPublicKey("302A0700").orElseThrow().id());
        }
    }

    @Test
    void aRevokedNameAndKeyCanBeEnrolledAgainWithoutLosingHistory(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("reenroll.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId oldId = new AgentId(UUID.randomUUID());
            store.save(record(oldId, TenantId.STANDALONE, "web-reinstalled", "302a0700", enrolled));
            store.markRevoked(TenantId.STANDALONE, oldId, enrolled.plusSeconds(60));

            AgentId newId = new AgentId(UUID.randomUUID());
            store.save(record(newId, TenantId.STANDALONE, "web-reinstalled", "302a0700", enrolled.plusSeconds(61)));

            assertTrue(store.findById(TenantId.STANDALONE, oldId).orElseThrow().isRevoked());
            assertEquals(newId, store.findByPublicKey("302a0700").orElseThrow().id());
            assertEquals(
                    newId,
                    store.findByName(TenantId.STANDALONE, "web-reinstalled")
                            .orElseThrow()
                            .id());
            assertEquals(2, store.list(TenantId.STANDALONE).size());
        }
    }

    @Test
    void publicKeyResolvesItsOwnerWithoutATenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId id = new AgentId(UUID.randomUUID());
            store.save(record(id, TenantId.STANDALONE, "web-08", "302a0800", enrolled));

            assertEquals(id, store.findByPublicKey("302a0800").orElseThrow().id());
            assertEquals(
                    TenantId.STANDALONE,
                    store.findByPublicKey("302a0800").orElseThrow().tenant());
            assertTrue(store.findByPublicKey("302a0999").isEmpty());
        }
    }

    private AgentRecord record(AgentId id, TenantId tenant, String name, String publicKey, Instant at) {
        return new AgentRecord(id, tenant, name, publicKey, "1.0.0", at, at, null);
    }

    @Test
    void lookupsNeverCrossTenants(@TempDir Path dir) {
        TenantId other = new TenantId(UUID.randomUUID());
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId id = new AgentId(UUID.randomUUID());
            store.save(record(id, "db-01", enrolled));

            assertTrue(store.findById(other, id).isEmpty());
            assertTrue(store.findByName(other, "db-01").isEmpty());
            assertTrue(store.findByName(TenantId.STANDALONE, "db-01").isPresent());
        }
    }

    @Test
    void activationRecordsTheVersionTheAgentAnnounced(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId id = new AgentId(UUID.randomUUID());
            store.save(record(id, "web-03", enrolled));

            Instant later = enrolled.plusSeconds(60);
            assertTrue(store.activateIfActive(TenantId.STANDALONE, id, 0, later, "1.2.3", false));
            AgentRecord read = store.findById(TenantId.STANDALONE, id).orElseThrow();
            assertEquals("1.2.3", read.agentVersion());
            assertEquals(later, read.lastSeenAt());

            assertTrue(store.activateIfActive(
                    TenantId.STANDALONE,
                    id,
                    0,
                    later.plusSeconds(60),
                    "x".repeat(AgentRecord.MAX_VERSION_CHARS + 1),
                    false));
            assertEquals(
                    "1.2.3",
                    store.findById(TenantId.STANDALONE, id).orElseThrow().agentVersion(),
                    "an unrepresentable version does not erase the last good one");
        }
    }

    @Test
    void markSeenOnlyTouchesTheNamedTenantRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId id = new AgentId(UUID.randomUUID());
            store.save(record(id, "web-02", enrolled));

            Instant later = enrolled.plusSeconds(600);
            store.markSeen(TenantId.STANDALONE, id, later);
            assertEquals(
                    later, store.findById(TenantId.STANDALONE, id).orElseThrow().lastSeenAt());

            store.markSeen(new TenantId(UUID.randomUUID()), id, enrolled.plusSeconds(99999));
            assertEquals(
                    later, store.findById(TenantId.STANDALONE, id).orElseThrow().lastSeenAt());
        }
    }

    /**
     * Revocation stamps the row instead of removing it: the audit chain refers to agents by id, so the
     * record of what was done to a machine has to outlive its management.
     */
    @Test
    void revocationStampsTheRowAndLeavesItReadable(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId id = new AgentId(UUID.randomUUID());
            store.save(record(id, "web-09", enrolled));

            Instant revoked = enrolled.plusSeconds(3600);
            store.markRevoked(TenantId.STANDALONE, id, revoked);

            AgentRecord read = store.findById(TenantId.STANDALONE, id).orElseThrow();
            assertTrue(read.isRevoked());
            assertEquals(revoked, read.revokedAt());
            assertEquals(enrolled, read.lastSeenAt(), "revoking must not rewrite when the machine last spoke");

            store.markRevoked(new TenantId(UUID.randomUUID()), id, revoked.plusSeconds(60));
            assertEquals(
                    revoked,
                    store.findById(TenantId.STANDALONE, id).orElseThrow().revokedAt());
        }
    }

    /**
     * The advertisement is a fact about the machine, not about a session: it outlives the session that wrote
     * it, it is monotonic, and it is tenant scoped like every other read here. An unknown id answers false
     * rather than throwing, because the read face asks about ids it deliberately has no opinion on.
     */
    @Test
    void theRunningCommandsAdvertisementIsMonotonicAndTenantScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId id = new AgentId(UUID.randomUUID());
            store.save(record(id, "web-cap", enrolled));

            assertFalse(
                    store.runningCommandsAdvertised(TenantId.STANDALONE, id),
                    "a freshly enrolled machine has promised nothing yet");
            assertFalse(
                    store.runningCommandsAdvertised(TenantId.STANDALONE, new AgentId(UUID.randomUUID())),
                    "an id nobody enrolled answers false rather than throwing");

            store.markRunningCommandsAdvertised(TenantId.STANDALONE, id);
            assertTrue(store.runningCommandsAdvertised(TenantId.STANDALONE, id));
            store.markRunningCommandsAdvertised(TenantId.STANDALONE, id);
            assertTrue(
                    store.runningCommandsAdvertised(TenantId.STANDALONE, id),
                    "a second handshake does not take the promise back");

            TenantId other = new TenantId(UUID.randomUUID());
            assertFalse(
                    store.runningCommandsAdvertised(other, id),
                    "another tenant cannot read this machine's advertisement");
            store.markRunningCommandsAdvertised(other, id);
            assertFalse(
                    store.runningCommandsAdvertised(other, id),
                    "and cannot write it either: the update is tenant scoped");
            assertTrue(store.runningCommandsAdvertised(TenantId.STANDALONE, id));
        }
    }

    @Test
    void aPageIsCutByTheDatabaseAndCountsTheWholeTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            for (int i = 1; i <= 5; i++) {
                store.save(record(
                        new AgentId(UUID.randomUUID()),
                        TenantId.STANDALONE,
                        "web-0" + i,
                        "302a09" + i + "0",
                        enrolled));
            }

            PageResult<AgentRecord> first =
                    store.page(TenantId.STANDALONE, ResolvedScope.all(), "caller", null, new PageRequest(1, 2));
            assertEquals(5, first.total(), "the total counts the tenant, not the page");
            assertEquals(2, first.records().size());
            assertEquals(3, first.pages());
            assertEquals(
                    List.of("web-01", "web-02"),
                    first.records().stream().map(AgentRecord::name).toList());

            PageResult<AgentRecord> last =
                    store.page(TenantId.STANDALONE, ResolvedScope.all(), "caller", null, new PageRequest(3, 2));
            assertEquals(5, last.total());
            assertEquals(
                    List.of("web-05"),
                    last.records().stream().map(AgentRecord::name).toList());
        }
    }

    @Test
    void aCustomScopePagesOnlyTheIdsItNames(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("agents.db"))) {
            JdbcAgentStore store = new JdbcAgentStore(fixture.jdbc());
            AgentId named = new AgentId(UUID.randomUUID());
            store.save(record(named, TenantId.STANDALONE, "web-01", "302a0a10", enrolled));
            store.save(record(new AgentId(UUID.randomUUID()), TenantId.STANDALONE, "web-02", "302a0a20", enrolled));

            ResolvedScope scope = ResolvedScope.empty().withIds(Set.of(named.value()));
            PageResult<AgentRecord> page =
                    store.page(TenantId.STANDALONE, scope, "caller", null, new PageRequest(1, 20));
            assertEquals(1, page.total(), "a row outside the scope is not counted");
            assertEquals(
                    List.of("web-01"),
                    page.records().stream().map(AgentRecord::name).toList());

            PageResult<AgentRecord> none =
                    store.page(TenantId.STANDALONE, ResolvedScope.empty(), "caller", null, new PageRequest(1, 20));
            assertEquals(0, none.total());
            assertTrue(none.records().isEmpty());
        }
    }

    private AgentRecord record(AgentId id, String name, Instant at) {
        return new AgentRecord(id, TenantId.STANDALONE, name, "302a0607", "1.0.0", at, at, null);
    }
}
