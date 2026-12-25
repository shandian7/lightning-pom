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
package com.lightningpom.core.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The comparison a chain cannot make about itself: the rows against a witness taken outside them.
 *
 * <p>{@code AuditChainTest} and the chain's own use cases prove that each row matches its predecessor, which is
 * exactly the property a careful rewrite preserves. The cases here are the ones that survive that check and still
 * have to be caught - a tail re-hashed after an edit, and rows removed from the end - plus the two answers a
 * caller must not have to guess at: no anchor has ever been taken, and the chain is shorter than the last witness.
 */
class AuditAnchorKeeperTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-12-03T00:00:00Z");

    @Test
    void aTenantThatNeverAuditedAnythingHasNoHeadToWitness() {
        FakeRecorder recorder = new FakeRecorder();
        AuditAnchorKeeper keeper = new AuditAnchorKeeper(recorder, new MemorySink());

        assertTrue(
                keeper.publish(TENANT, AT).isEmpty(), "an empty chain has no head, and the genesis value is not one");
    }

    @Test
    void theAnchorWitnessesTheHeadAndTheChainAgreesWithIt() {
        FakeRecorder recorder = new FakeRecorder().appending(3);
        MemorySink sink = new MemorySink();
        AuditAnchorKeeper keeper = new AuditAnchorKeeper(recorder, sink);

        AuditAnchor anchor = keeper.publish(TENANT, AT).orElseThrow();

        assertEquals(3, anchor.seq());
        assertEquals(recorder.headHash(), anchor.hash());
        assertTrue(keeper.verify(TENANT, 2).intact(), "a freshly anchored chain verifies");
    }

    /**
     * The case the whole mechanism exists for: every row is edited and every hash after it recomputed, so the
     * chain is internally consistent and the plain walk passes. The anchor still says what sequence three used to
     * be.
     */
    @Test
    void aTailThatWasRewrittenAndRehashedIsCaughtByTheAnchorNotByTheChain() {
        FakeRecorder recorder = new FakeRecorder().appending(3);
        AuditAnchorKeeper keeper = new AuditAnchorKeeper(recorder, new MemorySink());
        keeper.publish(TENANT, AT);

        recorder.rewriteFrom(2, "rewritten by whoever owns the database");

        assertTrue(
                AuditChain.firstViolation(recorder.entries()).isEmpty(),
                "the rewrite has to be consistent, or this case would be testing the chain walk instead");
        AuditAnchorKeeper.AnchorVerdict verdict = keeper.verify(TENANT, 2);

        assertFalse(verdict.intact(), "a consistently rewritten tail passed the anchor comparison");
        assertTrue(
                verdict.problem().contains("rewritten"), "the verdict has to say what happened: " + verdict.problem());
    }

    @Test
    void aChainShorterThanItsAnchorIsReportedAsARemoval() {
        FakeRecorder recorder = new FakeRecorder().appending(3);
        AuditAnchorKeeper keeper = new AuditAnchorKeeper(recorder, new MemorySink());
        keeper.publish(TENANT, AT);

        recorder.truncateTo(2);

        AuditAnchorKeeper.AnchorVerdict verdict = keeper.verify(TENANT, 2);
        assertFalse(verdict.intact());
        assertTrue(verdict.problem().contains("removed"), "the verdict has to name the removal: " + verdict.problem());
    }

    /**
     * Publishing after a removal would make the shorter chain the new truth, so the keeper refuses instead - and
     * the refusal is what the scheduler logs as the incident.
     */
    @Test
    void publishingBehindTheLastAnchorIsRefusedRatherThanAccepted() {
        FakeRecorder recorder = new FakeRecorder().appending(3);
        AuditAnchorKeeper keeper = new AuditAnchorKeeper(recorder, new MemorySink());
        keeper.publish(TENANT, AT);

        recorder.truncateTo(2);

        assertThrows(IllegalStateException.class, () -> keeper.publish(TENANT, AT.plusSeconds(60)));
    }

    @Test
    void aBrokenLinkIsNamedByItsSequence() {
        FakeRecorder recorder = new FakeRecorder().appending(3);
        AuditAnchorKeeper keeper = new AuditAnchorKeeper(recorder, new MemorySink());
        keeper.publish(TENANT, AT);

        recorder.breakLinkAt(2);

        AuditAnchorKeeper.AnchorVerdict verdict = keeper.verify(TENANT, 2);
        assertFalse(verdict.intact());
        assertTrue(verdict.problem().contains("2"), "the verdict has to name the entry: " + verdict.problem());
    }

    @Test
    void aDeploymentThatAnchorsNothingSaysSoInsteadOfClaimingIntact() {
        AuditAnchorKeeper keeper = new AuditAnchorKeeper(new FakeRecorder().appending(2), new MemorySink());

        AuditAnchorKeeper.AnchorVerdict verdict = keeper.verify(TENANT, 2);

        assertFalse(verdict.intact());
        assertFalse(verdict.anchored(), "there is no anchor, so the answer is not 'anchored and intact'");
        assertTrue(verdict.problem().contains("no anchor"), verdict.problem());
    }

    /** A chain in memory, with the three edits that matter: consistent rewrite, truncation, broken link. */
    private static final class FakeRecorder implements AuditRecorder {

        private final List<AuditChainEntry> entries = new ArrayList<>();
        private String salt = "";

        FakeRecorder appending(int count) {
            for (int at = 0; at < count; at++) {
                append(AuditEvent.of(TENANT, "actor", "agent.file.write", "target/" + at, salt + "detail-" + at, AT));
            }
            return this;
        }

        @Override
        public void append(AuditEvent event) {
            long seq = entries.size() + 1L;
            String previous =
                    entries.isEmpty() ? AuditChain.GENESIS : entries.getLast().hash();
            entries.add(new AuditChainEntry(seq, event, AuditChain.hashOf(seq, event, previous), previous));
        }

        /** Replaces the detail of every row from {@code from} on and recomputes the links above them. */
        void rewriteFrom(long from, String detail) {
            for (int at = (int) from - 1; at < entries.size(); at++) {
                AuditChainEntry old = entries.get(at);
                AuditEvent event = AuditEvent.of(
                        old.event().tenant(),
                        old.event().actor(),
                        old.event().action(),
                        old.event().target(),
                        detail,
                        old.event().occurredAt());
                String previous =
                        at == 0 ? AuditChain.GENESIS : entries.get(at - 1).hash();
                entries.set(
                        at,
                        new AuditChainEntry(old.seq(), event, AuditChain.hashOf(old.seq(), event, previous), previous));
            }
        }

        void truncateTo(int size) {
            while (entries.size() > size) {
                entries.removeLast();
            }
        }

        void breakLinkAt(long seq) {
            int index = (int) seq - 1;
            AuditChainEntry entry = entries.get(index);
            entries.set(index, new AuditChainEntry(entry.seq(), entry.event(), entry.hash(), AuditChain.GENESIS));
        }

        String headHash() {
            return entries.getLast().hash();
        }

        List<AuditChainEntry> entries() {
            return List.copyOf(entries);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return entries.stream()
                    .filter(entry -> entry.seq() > seq)
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            List<AuditChainEntry> page = new ArrayList<>();
            for (int at = entries.size() - 1; at >= 0 && page.size() < limit; at--) {
                if (entries.get(at).seq() < seq) {
                    page.add(entries.get(at));
                }
            }
            return page;
        }
    }

    /** Keeps one anchor per tenant and applies the same refusals the file sink does. */
    private static final class MemorySink implements AuditAnchorSink {

        private final Map<TenantId, AuditAnchor> anchors = new HashMap<>();

        @Override
        public boolean enabled() {
            return true;
        }

        @Override
        public void publish(AuditAnchor anchor) {
            AuditAnchor previous = anchors.get(anchor.tenant());
            if (previous != null && anchor.seq() < previous.seq()) {
                throw new IllegalStateException("refusing to go backwards");
            }
            anchors.put(anchor.tenant(), anchor);
        }

        @Override
        public Optional<AuditAnchor> latest(TenantId tenant) {
            return Optional.ofNullable(anchors.get(tenant));
        }
    }
}
