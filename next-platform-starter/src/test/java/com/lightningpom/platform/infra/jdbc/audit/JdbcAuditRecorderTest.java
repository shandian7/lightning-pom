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
package com.lightningpom.platform.infra.jdbc.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.platform.controlplane.audit.AuditSourceAddress;
import com.lightningpom.platform.infra.jdbc.ChainHeadBackfillScenario;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAuditRecorderTest {

    private final TenantId tenant = TenantId.STANDALONE;

    @Test
    void appendsChainSequentially(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("audit.db"))) {
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
            for (int i = 0; i < 3; i++) {
                recorder.append(event("identity.login", i));
            }

            List<AuditChainEntry> chain = recorder.chainAfter(tenant, 0, 100);
            assertEquals(3, chain.size());
            assertEquals(1L, chain.getFirst().seq());
            assertEquals(3L, chain.get(2).seq());
            assertEquals(AuditChain.GENESIS, chain.getFirst().prevHash());
            assertEquals(chain.getFirst().hash(), chain.get(1).prevHash());
            assertTrue(AuditChain.firstViolation(chain).isEmpty());
        }
    }

    @Test
    void readingOnlyReturnsOwnTenant(@TempDir Path dir) {
        TenantId other = new TenantId(UUID.randomUUID());
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("audit.db"))) {
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
            recorder.append(event("identity.login", 0));
            recorder.append(
                    new AuditEvent(UUID.randomUUID(), other, "u2", "identity.user.create", "", "", Instant.now()));

            assertEquals(1, recorder.chainAfter(tenant, 0, 100).size());
            assertEquals(1, recorder.chainAfter(other, 0, 100).size());
            assertEquals(
                    "identity.login",
                    recorder.chainAfter(tenant, 0, 100).getFirst().event().action());
        }
    }

    /**
     * The storage half of "the last page in one request". This read has exactly one way to be wrong that the
     * forward read cannot be — the order — and that way is the expensive kind: `seq < ?` handed back
     * oldest-first still returns real rows with real hashes, so a caller would show somebody who left three
     * years ago as the newest record in the tenant and report the page intact.
     */
    @Test
    void readingBackwardsReturnsNewestFirstInsideItsOwnTenant(@TempDir Path dir) {
        TenantId other = new TenantId(UUID.randomUUID());
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tail.db"))) {
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
            for (int i = 0; i < 5; i++) {
                recorder.append(event("identity.login", i));
            }
            recorder.append(
                    new AuditEvent(UUID.randomUUID(), other, "u2", "identity.user.create", "", "", Instant.now()));

            List<AuditChainEntry> tail = recorder.chainBefore(tenant, Long.MAX_VALUE, 2);
            assertEquals(
                    List.of(5L, 4L),
                    tail.stream().map(AuditChainEntry::seq).toList(),
                    "newest first, which is the contract the port promises and the only reason it exists");

            assertEquals(
                    5,
                    recorder.chainBefore(tenant, Long.MAX_VALUE, 100).size(),
                    "a window open at the top walks the whole short chain without a cursor");
            assertEquals(
                    3,
                    recorder.chainBefore(tenant, 4, 100).size(),
                    "and `seq <` excludes the row the cursor names, the same way the forward read excludes its own");
            assertEquals(
                    1,
                    recorder.chainBefore(other, Long.MAX_VALUE, 10).size(),
                    "still one tenant per read — the direction is not a licence to cross tenants");

            List<AuditChainEntry> whole = recorder.chainAfter(tenant, 0, 100);
            List<AuditChainEntry> ascendingTail = new ArrayList<>(tail);
            Collections.reverse(ascendingTail);
            assertEquals(
                    whole.get(2).hash(),
                    ascendingTail.getFirst().prevHash(),
                    "the row sitting just below a back-to-front page is exactly the anchor a caller needs to "
                            + "verify it, and the store hands it back rather than making the caller fetch it");
            assertTrue(
                    AuditChain.firstViolationAfter(ascendingTail, whole.get(2).hash())
                            .isEmpty(),
                    "and with that anchor the two rows verify, which is what the use case builds on");
        }
    }

    /**
     * The default delivery is the one whose databases already contain chains, so the head migration's
     * backfill runs here on every build and not only when someone points a MySQL at the suite. Same
     * scenario as the MySQL copy in {@code MysqlDialectTest}: the two vendors ship separate DDL for this
     * table and an adopted-but-wrong head forks the history quietly.
     */
    @Test
    void theHeadMigrationAdoptsAnExistingChain(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("head-backfill.db"))) {
            ChainHeadBackfillScenario.assertAdoptsTheExistingHead(
                    fixture.jdbc(), fixture.dataSource(), DatabaseVendor.SQLITE);
        }
    }

    @Test
    void aRewrittenRowBreaksEveryLaterHash(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("audit.db"))) {
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
            recorder.append(event("identity.login", 0));
            recorder.append(event("identity.password.change", 1));

            List<AuditChainEntry> original = recorder.chainAfter(tenant, 0, 100);
            AuditChainEntry second = original.get(1);
            AuditEvent tampered = new AuditEvent(
                    second.event().id(),
                    second.event().tenant(),
                    second.event().actor(),
                    second.event().action(),
                    second.event().target(),
                    "edited after the fact",
                    second.event().occurredAt());

            List<AuditChainEntry> doctored = new ArrayList<>(original);
            doctored.set(1, new AuditChainEntry(second.seq(), tampered, second.hash(), second.prevHash()));

            OptionalLong broken = AuditChain.firstViolation(doctored);
            assertTrue(broken.isPresent());
            assertEquals(2L, broken.getAsLong());
            assertFalse(AuditChain.firstViolation(original).isPresent());
        }
    }

    @Test
    void appendAddsTheBoundRequestAddressOnlyWhenDetailNamesNoSource(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("source-ip.db"))) {
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
            AuditSourceAddress.call("203.0.113.9", () -> {
                recorder.append(event("identity.password.change", 0));
                return null;
            });
            AuditSourceAddress.call("198.51.100.7", () -> {
                recorder.append(new AuditEvent(
                        UUID.randomUUID(),
                        TenantId.STANDALONE,
                        "user-1",
                        "identity.login",
                        "session/x",
                        "source=203.0.113.9 roles=[OWNER]",
                        Instant.parse("2026-11-01T00:00:02Z")));
                return null;
            });
            recorder.append(AuditEvent.of(
                    TenantId.STANDALONE,
                    "system",
                    "identity.login",
                    "session/y",
                    "detail scheduled",
                    Instant.parse("2026-11-01T00:00:03Z")));

            List<AuditChainEntry> chain = recorder.chainAfter(TenantId.STANDALONE, 0, 10);
            assertEquals("source=203.0.113.9 detail 0", chain.get(0).event().detail());
            assertEquals(
                    "source=203.0.113.9 roles=[OWNER]", chain.get(1).event().detail());
            assertEquals("detail scheduled", chain.get(2).event().detail());
            assertFalse(AuditChain.firstViolation(chain).isPresent());
        }
    }

    private AuditEvent event(String action, int index) {
        return AuditEvent.of(
                TenantId.STANDALONE,
                "user-1",
                action,
                "agent/demo",
                "detail " + index,
                Instant.parse("2026-11-01T00:00:00Z").plusSeconds(index));
    }
}
