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
package com.lightningpom.audit.infra.jdbc.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditAnchor;
import com.lightningpom.core.audit.AuditAnchorKeeper;
import com.lightningpom.core.audit.AuditAnchorSink;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The rewrite a database administrator can perform and the chain check cannot see, caught by the anchor.
 *
 * <p>Nothing in the schema stops an UPDATE on {@code audit_event}: the append-only rule is the port's shape and
 * the application account's grants, not a trigger. That is the threat this pair of cases models - someone with
 * the database edits a row and recomputes every hash above it, or deletes the tail and moves the head back. Both
 * leave a chain that verifies link by link, because both preserve the only property the links encode.
 *
 * <p>The anchor is the fact that rewrite cannot restate: it was taken before the edit and lives on another
 * surface. These cases are the reason {@code AuditAnchorKeeper} exists, run against the real recorder and the real
 * schema rather than a fake chain, so the hash that is compared is the one the product writes.
 */
class AuditAnchorTamperTest {

    private static final Instant AT = Instant.parse("2026-12-03T00:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void aRewrittenTailThatStillVerifiesLinkByLinkFailsTheAnchorComparison(@TempDir Path dir) throws Exception {
        try (HikariDataSource dataSource = sqlite(dir.resolve("rewritten.db"))) {
            JdbcTemplate jdbc = migrate(dataSource);
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(jdbc, DatabaseVendor.SQLITE);
            append(dataSource, recorder, 5);

            AuditAnchorKeeper keeper = new AuditAnchorKeeper(recorder, new MemorySink());
            keeper.publish(TENANT, AT);

            rewriteFrom(jdbc, recorder, 3, "what the record now claims happened");

            List<AuditChainEntry> chain = recorder.chainAfter(TENANT, 0, 100);
            assertTrue(
                    AuditChain.firstViolation(chain).isEmpty(),
                    "the rewrite has to leave the chain internally consistent, or this case proves nothing new");

            AuditAnchorKeeper.AnchorVerdict verdict = keeper.verify(TENANT, 2);
            assertFalse(verdict.intact(), "a consistently rewritten tail passed the comparison it exists to fail");
            assertTrue(verdict.problem().contains("rewritten"), verdict.problem());
        }
    }

    /**
     * Deleting the newest rows and moving the head back leaves a perfectly valid shorter chain - a prefix is a
     * chain. Only the witness says the prefix is not the whole story.
     */
    @Test
    void aTruncatedTailThatStillVerifiesIsCaughtByTheAnchor(@TempDir Path dir) throws Exception {
        try (HikariDataSource dataSource = sqlite(dir.resolve("truncated.db"))) {
            JdbcTemplate jdbc = migrate(dataSource);
            JdbcAuditRecorder recorder = new JdbcAuditRecorder(jdbc, DatabaseVendor.SQLITE);
            append(dataSource, recorder, 5);

            AuditAnchorKeeper keeper = new AuditAnchorKeeper(recorder, new MemorySink());
            keeper.publish(TENANT, AT);

            List<AuditChainEntry> chain = recorder.chainAfter(TENANT, 0, 100);
            AuditChainEntry last = chain.get(2);
            jdbc.update("DELETE FROM audit_event WHERE tenant_id = ? AND seq > ?", TENANT.toString(), last.seq());
            jdbc.update(
                    "UPDATE chain_head SET seq = ?, last_hash = ? WHERE tenant_id = ?",
                    last.seq(),
                    last.hash(),
                    TENANT.toString());

            List<AuditChainEntry> remaining = recorder.chainAfter(TENANT, 0, 100);
            assertEquals(3, remaining.size());
            assertTrue(AuditChain.firstViolation(remaining).isEmpty(), "a prefix of a valid chain is a valid chain");

            AuditAnchorKeeper.AnchorVerdict verdict = keeper.verify(TENANT, 2);
            assertFalse(verdict.intact(), "three rows where five were anchored is a removal, not a shorter history");
            assertTrue(verdict.problem().contains("removed"), verdict.problem());
        }
    }

    /**
     * Edits every row from {@code from} on and recomputes the links, the way a careful rewrite would. The head row
     * moves with it, so nothing in the database contradicts the new story.
     */
    private static void rewriteFrom(JdbcTemplate jdbc, JdbcAuditRecorder recorder, long from, String detail) {
        List<AuditChainEntry> chain = recorder.chainAfter(TENANT, 0, 100);
        String previous =
                from == 1 ? AuditChain.GENESIS : chain.get((int) from - 2).hash();
        for (AuditChainEntry entry : chain) {
            if (entry.seq() < from) {
                continue;
            }
            AuditEvent rewritten = new AuditEvent(
                    entry.event().id(),
                    entry.event().tenant(),
                    entry.event().actor(),
                    entry.event().action(),
                    entry.event().target(),
                    detail,
                    entry.event().occurredAt());
            String hash = AuditChain.hashOf(entry.seq(), rewritten, previous);
            jdbc.update(
                    "UPDATE audit_event SET detail = ?, prev_hash = ?, hash = ? WHERE tenant_id = ? AND seq = ?",
                    detail,
                    previous,
                    hash,
                    TENANT.toString(),
                    entry.seq());
            previous = hash;
        }
        jdbc.update("UPDATE chain_head SET last_hash = ? WHERE tenant_id = ?", previous, TENANT.toString());
    }

    private static void append(HikariDataSource dataSource, JdbcAuditRecorder recorder, int count) {
        UnitOfWork transaction = new SpringUnitOfWork(new DataSourceTransactionManager(dataSource));
        for (int at = 0; at < count; at++) {
            final int index = at;
            transaction.run(() -> {
                recorder.append(AuditEvent.of(
                        TENANT,
                        "operator",
                        "agent.file.write",
                        "config/" + index,
                        "the original record " + index,
                        AT.plusSeconds(index)));
                return null;
            });
        }
    }

    private static HikariDataSource sqlite(Path database) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + database + "?busy_timeout=2000");
        config.setMaximumPoolSize(2);
        return new HikariDataSource(config);
    }

    private static JdbcTemplate migrate(HikariDataSource dataSource) {
        new FlywayMigrator(dataSource);
        return new JdbcTemplate(dataSource);
    }

    /** One anchor per tenant, kept in memory: this class is about the comparison, not about the file format. */
    private static final class MemorySink implements AuditAnchorSink {

        private final Map<TenantId, AuditAnchor> anchors = new HashMap<>();

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public void publish(AuditAnchor anchor) {
            anchors.put(anchor.tenant(), anchor);
        }

        @Override
        public Optional<AuditAnchor> latest(TenantId tenant) {
            return Optional.ofNullable(anchors.get(tenant));
        }
    }
}
