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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The page arithmetic the four whole-chain audit reads now share, pinned once instead of four times.
 *
 * <p>The interesting claims are the bounds: a short page is the beginning, a full page at the cap is not the
 * beginning (the walker cannot know without reading one more row), a caller's own bound stops the walk without
 * claiming completeness, and the backward window fetches one extra row so its bottom link can be verified and
 * "is there anything older" is answered rather than inferred. The existing use-case suites pin the same behaviour
 * through each read; this class pins the copy a future read will inherit.
 */
class AuditChainWalkerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-13T09:00:00Z");

    @Test
    void aForwardWalkVisitsEveryPageAndReachesTheBeginning() {
        Chains audit = new Chains(chain(7));
        List<Long> visited = new ArrayList<>();

        AuditChainWalker.Walk walk = AuditChainWalker.forward(audit, TENANT, 3, 1_000, page -> {
            page.forEach(entry -> visited.add(entry.seq()));
            return false;
        });

        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L), visited);
        assertEquals(7, walk.eventsRead());
        assertTrue(walk.complete(), "the last page was short, so the beginning of the chain was reached");
    }

    @Test
    void aForwardWalkThatStopsAtTheCapDoesNotClaimCompleteness() {
        AuditChainWalker.Walk walk = AuditChainWalker.forward(new Chains(chain(10)), TENANT, 2, 4, page -> false);

        assertEquals(4, walk.eventsRead(), "the cap is counted in chain rows, and both full pages were read");
        assertFalse(walk.complete(), "older rows exist below the cap, and the answer must say they were not read");
    }

    /**
     * Pinned on purpose: when the cap lands exactly on a full page the walker still reports incomplete. The old
     * four copies could not tell either - learning that the page was the last one costs one extra read - and a
     * refactor that quietly turns this into {@code true} changes what the operations page promises.
     */
    @Test
    void aForwardWalkWhoseCapCoincidesWithTheLastFullPageIsStillIncomplete() {
        AuditChainWalker.Walk walk = AuditChainWalker.forward(new Chains(chain(10)), TENANT, 5, 10, page -> false);

        assertEquals(10, walk.eventsRead());
        assertFalse(walk.complete());
    }

    @Test
    void aForwardWalkStoppedByItsOwnBoundReportsThatItStopped() {
        AuditChainWalker.Walk walk = AuditChainWalker.forward(new Chains(chain(10)), TENANT, 2, 1_000, page -> true);

        assertEquals(2, walk.eventsRead(), "the caller's bound is read after the page that filled it");
        assertFalse(walk.complete());
    }

    @Test
    void anEmptyChainIsCompleteAndNeverCallsTheVisitor() {
        boolean[] visited = {false};

        AuditChainWalker.Walk walk = AuditChainWalker.forward(new Chains(List.of()), TENANT, 3, 10, page -> {
            visited[0] = true;
            return false;
        });

        assertFalse(visited[0], "there is no page to visit");
        assertEquals(0, walk.eventsRead());
        assertTrue(walk.complete());
    }

    @Test
    void aBackwardWalkStartsAtTheNewestEndAndReachesTheBeginning() {
        Chains audit = new Chains(chain(10));
        List<List<Long>> pages = new ArrayList<>();

        AuditChainWalker.Walk walk = AuditChainWalker.backward(audit, TENANT, 3, 1_000, page -> {
            pages.add(page.stream().map(AuditChainEntry::seq).toList());
            return false;
        });

        assertEquals(List.of(List.of(10L, 9L, 8L), List.of(7L, 6L, 5L), List.of(4L, 3L, 2L), List.of(1L)), pages);
        assertEquals(10, walk.eventsRead());
        assertTrue(walk.complete());
    }

    @Test
    void aBackwardWalkStoppedByItsOwnBoundReportsIncompleteness() {
        AuditChainWalker.Walk walk = AuditChainWalker.backward(new Chains(chain(10)), TENANT, 2, 1_000, page -> true);

        assertEquals(2, walk.eventsRead());
        assertFalse(walk.complete(), "the own-row bound was filled on a full page: older rows were never looked at");
    }

    /**
     * The forward window cannot know whether more rows follow a full page; it says "possibly". The tail window
     * does know, because it asked for one row more - and that difference is what the console's paging hint reads.
     */
    @Test
    void aFullForwardPageMayOrMayNotHaveMoreAndOnlyTheTailKnows() {
        Chains audit = new Chains(chain(4));

        AuditChainWalker.ForwardPage forward = AuditChainWalker.ForwardPage.after(audit, TENANT, 0, 4);
        assertEquals(4, forward.entries().size());
        assertTrue(forward.possiblyMore(), "the page is full, and that is all this read can know");

        AuditChainWalker.BackwardPage backward = AuditChainWalker.BackwardPage.before(audit, TENANT, Long.MAX_VALUE, 4);
        assertEquals(4, backward.entries().size());
        assertFalse(backward.hasOlder(), "the tail probed one row past its own last entry and found nothing");
    }

    @Test
    void theBackwardWindowKeepsTheExtraRowAsTheAnchorAndDoesNotReturnIt() {
        Chains audit = new Chains(chain(5));

        AuditChainWalker.BackwardPage page = AuditChainWalker.BackwardPage.before(audit, TENANT, Long.MAX_VALUE, 2);

        assertEquals(
                List.of(5L, 4L),
                page.entries().stream().map(AuditChainEntry::seq).toList());
        assertTrue(page.hasOlder(), "row three was fetched as the anchor and left out of the answer");
        assertEquals(
                "hash-3",
                page.anchor(),
                "the row just below the page is the predecessor a backward page verifies against");
        assertEquals(3, audit.lastBeforeLimit, "the window asks for limit + 1 rows: one is the anchor");
    }

    @Test
    void aBackwardWindowThatReachesTheBeginningAnchorsAtTheGenesis() {
        Chains audit = new Chains(chain(3));

        AuditChainWalker.BackwardPage page = AuditChainWalker.BackwardPage.before(audit, TENANT, Long.MAX_VALUE, 5);

        assertEquals(
                List.of(3L, 2L, 1L),
                page.entries().stream().map(AuditChainEntry::seq).toList());
        assertFalse(page.hasOlder());
        assertEquals(
                AuditChain.GENESIS, page.anchor(), "there is no row below the page, so the chain starts at genesis");
    }

    @Test
    void theBackwardWindowIsAnImmutableAnswer() {
        AuditChainWalker.BackwardPage page =
                AuditChainWalker.BackwardPage.before(new Chains(chain(2)), TENANT, Long.MAX_VALUE, 5);

        assertThrows(UnsupportedOperationException.class, () -> page.entries().add(null));
    }

    private static List<AuditChainEntry> chain(int length) {
        List<AuditChainEntry> entries = new ArrayList<>();
        String previous = AuditChain.GENESIS;
        for (int i = 1; i <= length; i++) {
            AuditEvent event =
                    AuditEvent.of(TENANT, "operator", "test.event", "target/" + i, "detail " + i, AT.plusSeconds(i));
            String hash = "hash-" + i;
            entries.add(new AuditChainEntry(i, event, hash, previous));
            previous = hash;
        }
        return entries;
    }

    private static final class Chains implements AuditRecorder {

        private final List<AuditChainEntry> entries;
        private int lastBeforeLimit;

        Chains(List<AuditChainEntry> entries) {
            this.entries = List.copyOf(entries);
        }

        @Override
        public void append(AuditEvent event) {
            throw new UnsupportedOperationException("reading only");
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return entries.stream()
                    .filter(entry -> entry.event().tenant().equals(tenant) && entry.seq() > seq)
                    .sorted((a, b) -> Long.compare(a.seq(), b.seq()))
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            lastBeforeLimit = limit;
            return entries.stream()
                    .filter(entry -> entry.event().tenant().equals(tenant) && entry.seq() < seq)
                    .sorted((a, b) -> Long.compare(b.seq(), a.seq()))
                    .limit(limit)
                    .toList();
        }
    }
}
