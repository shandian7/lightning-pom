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
package com.lightningpom.audit.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditAnchor;
import com.lightningpom.core.audit.AuditAnchorKeeper;
import com.lightningpom.core.audit.AuditAnchorSink;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.TenantVisibility;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The pass, not the schedule: what one tick does with three tenants, one of which refuses.
 *
 * <p>Two behaviours are load-bearing. A disabled sink must produce zero anchors and no exception - the deployment
 * chose not to anchor, and a job that failed on every tick would be noise on top of the decision. A tenant whose
 * publish is refused (a chain shorter than its last witness) must not stop the tenants after it: the refusal is a
 * finding about one chain, and starving the others of a witness would turn one incident into a fleet-wide blind
 * spot.
 */
class AuditAnchorSchedulerTest {

    private static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void aDisabledSinkAnchorsNothingAndRaisesNothing() {
        AuditAnchorSink sink = new Disabled();
        AuditAnchorScheduler scheduler = new AuditAnchorScheduler(
                tenants(tenant("00000000-0000-0000-0000-0000000000e4"), tenant("00000000-0000-0000-0000-0000000000e5")),
                new AuditAnchorKeeper(new Chain(), sink),
                sink,
                CLOCK);

        assertEquals(0, scheduler.tick(NOW), "a deployment that does not anchor has nothing to report");
    }

    @Test
    void everyTenantWithRowsIsAnchoredOncePerPass() {
        Chain chain = new Chain()
                .withRows("00000000-0000-0000-0000-0000000000e1", 2)
                .withRows("00000000-0000-0000-0000-0000000000e2", 4);
        MemorySink sink = new MemorySink();
        AuditAnchorScheduler scheduler = new AuditAnchorScheduler(
                tenants(tenant("00000000-0000-0000-0000-0000000000e1"), tenant("00000000-0000-0000-0000-0000000000e2")),
                new AuditAnchorKeeper(chain, sink),
                sink,
                CLOCK);

        assertEquals(2, scheduler.tick(NOW));
        assertEquals(2, sink.anchors.size(), "both tenants carry a witness");
        assertEquals(
                4,
                sink.anchors
                        .get(TenantId.parse("00000000-0000-0000-0000-0000000000e2"))
                        .seq());
    }

    /**
     * The refusing tenant is the one whose chain got shorter than its last witness. The pass counts the other
     * tenant's anchor and reports the failure - it does not retry the refusal, because a second pass would write
     * the same contradiction.
     */
    @Test
    void oneRefusedTenantDoesNotStopTheRest() {
        String broken = "00000000-0000-0000-0000-0000000000f1";
        String healthy = "00000000-0000-0000-0000-0000000000f2";
        Chain chain = new Chain().withRows(broken, 3).withRows(healthy, 1);
        MemorySink sink = new MemorySink();
        // A witness ahead of the row count is exactly what a truncation leaves behind.
        sink.publish(new AuditAnchor(TenantId.parse(broken), 5, "c".repeat(64), NOW.minusSeconds(600)));
        AuditAnchorScheduler scheduler = new AuditAnchorScheduler(
                tenants(tenant(broken), tenant(healthy)), new AuditAnchorKeeper(chain, sink), sink, CLOCK);

        assertEquals(1, scheduler.tick(NOW), "the healthy tenant still gets its witness");
        assertEquals(5, sink.anchors.get(TenantId.parse(broken)).seq(), "the refusal left the old witness alone");
        assertEquals(1, sink.anchors.get(TenantId.parse(healthy)).seq());
    }

    @Test
    void aTenantThatNeverAuditedIsSkippedRatherThanAnchoredAtGenesis() {
        Chain chain = new Chain().withRows("00000000-0000-0000-0000-0000000000e3", 0);
        MemorySink sink = new MemorySink();
        AuditAnchorScheduler scheduler = new AuditAnchorScheduler(
                tenants(tenant("00000000-0000-0000-0000-0000000000e3")),
                new AuditAnchorKeeper(chain, sink),
                sink,
                CLOCK);

        assertEquals(0, scheduler.tick(NOW));
        assertTrue(sink.anchors.isEmpty(), "a chain with no rows has no head to witness");
    }

    /**
     * A rewrite that keeps the links valid is the case the comparison exists for, and the pass must not paper over
     * it by anchoring the new story on top of the old witness.
     */
    @Test
    void aChainThatDisagreesWithItsLastAnchorIsNotReAnchored() {
        String tenant = "00000000-0000-0000-0000-0000000000f3";
        Chain chain = new Chain().withRows(tenant, 3);
        MemorySink sink = new MemorySink();
        AuditAnchorKeeper keeper = new AuditAnchorKeeper(chain, sink);
        keeper.publish(TenantId.parse(tenant), NOW);
        AuditAnchor first = sink.anchors.get(TenantId.parse(tenant));

        chain.rewriteFrom(tenant, 2, "what the record now claims");

        AuditAnchorScheduler scheduler = new AuditAnchorScheduler(tenants(tenant(tenant)), keeper, sink, CLOCK);
        assertEquals(
                0, scheduler.tick(NOW.plusSeconds(900)), "a chain that contradicts its witness is not witnessed again");
        assertEquals(first, sink.anchors.get(TenantId.parse(tenant)), "the earlier witness stays the last word");
        assertEquals(3, keeper.verify(TenantId.parse(tenant), 2).anchoredSeq(), "the anchor itself was not moved");
    }

    private static TenantRecord tenant(String id) {
        return new TenantRecord(
                TenantId.parse(id),
                "tenant-" + id.substring(id.length() - 2),
                TenantStatus.ACTIVE,
                TenantVisibility.PUBLIC,
                NOW);
    }

    private static TenantStore tenants(TenantRecord... records) {
        return new TenantStore() {
            @Override
            public void create(TenantId tenant, String displayName, Instant at) {
                throw new UnsupportedOperationException("read-only in this test");
            }

            @Override
            public Optional<String> displayNameOf(TenantId tenant) {
                return Optional.empty();
            }

            @Override
            public List<TenantRecord> listAll() {
                return List.of(records);
            }
        };
    }

    /** One chain per tenant, as long as the test says. */
    private static final class Chain implements AuditRecorder {

        private final Map<TenantId, List<AuditChainEntry>> chains = new HashMap<>();

        Chain withRows(String tenant, int rows) {
            TenantId id = TenantId.parse(tenant);
            List<AuditChainEntry> entries = new ArrayList<>();
            String previous = AuditChain.GENESIS;
            for (int at = 1; at <= rows; at++) {
                AuditEvent event = AuditEvent.of(id, "operator", "agent.file.write", "t/" + at, "d" + at, NOW);
                String hash = AuditChain.hashOf(at, event, previous);
                entries.add(new AuditChainEntry(at, event, hash, previous));
                previous = hash;
            }
            chains.put(id, entries);
            return this;
        }

        /** Edits every row from {@code from} on and recomputes the links, leaving a valid but different chain. */
        void rewriteFrom(String tenant, long from, String detail) {
            TenantId id = TenantId.parse(tenant);
            List<AuditChainEntry> entries = new ArrayList<>(chains.get(id));
            String previous =
                    from == 1 ? AuditChain.GENESIS : entries.get((int) from - 2).hash();
            for (int at = (int) from - 1; at < entries.size(); at++) {
                AuditChainEntry old = entries.get(at);
                AuditEvent event = AuditEvent.of(
                        id,
                        old.event().actor(),
                        old.event().action(),
                        old.event().target(),
                        detail,
                        old.event().occurredAt());
                String hash = AuditChain.hashOf(old.seq(), event, previous);
                entries.set(at, new AuditChainEntry(old.seq(), event, hash, previous));
                previous = hash;
            }
            chains.put(id, entries);
        }

        @Override
        public void append(AuditEvent event) {
            throw new UnsupportedOperationException("the scheduler only reads");
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return chains.getOrDefault(tenant, List.of()).stream()
                    .filter(entry -> entry.seq() > seq)
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            List<AuditChainEntry> all = chains.getOrDefault(tenant, List.of());
            List<AuditChainEntry> page = new ArrayList<>();
            for (int at = all.size() - 1; at >= 0 && page.size() < limit; at--) {
                if (all.get(at).seq() < seq) {
                    page.add(all.get(at));
                }
            }
            return page;
        }
    }

    private static final class Disabled implements AuditAnchorSink {

        @Override
        public boolean enabled() {
            return false;
        }

        @Override
        public void publish(AuditAnchor anchor) {
            throw new IllegalStateException("disabled");
        }

        @Override
        public Optional<AuditAnchor> latest(TenantId tenant) {
            return Optional.empty();
        }
    }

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
