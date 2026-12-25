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
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Reading the chain from the end, which is where an operator is standing.
 *
 * <p>The interesting part is not the ordering — a caller can reverse a list themselves — it is what a
 * back-to-front page is allowed to claim about its own integrity. A hash link is only checkable against the
 * row before it, so the bottom of a tail page has no predecessor inside the page. This class pins the answer
 * the use case gives: fetch one row more, use it as the anchor, and let the same row also be the exact answer
 * to "is there anything older".
 */
class ReadAuditChainUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-03T09:00:00Z");

    private final Principal owner = new Principal("operator", TENANT, Set.of(Role.OWNER));

    @Test
    void theNewestPageComesBackNewestFirst() {
        Chains audit = new Chains(chain(5));

        ReadAuditChainUseCase.AuditTail tail = new ReadAuditChainUseCase(audit).tail(owner, TENANT, Long.MAX_VALUE, 2);

        assertEquals(List.of(5L, 4L), seqs(tail), "the row the operator wants is the one at the front");
        assertTrue(tail.hasOlder(), "row three was fetched as the anchor and left out of the answer");
        assertTrue(tail.intact());
    }

    /**
     * The reason the extra row exists. Anchoring this page at the genesis — the obvious simplification — would
     * report {@code brokenAtSeq = 3} on a perfectly healthy chain, because event 3's predecessor is event 2 and
     * event 2 sits below the page. A tail read that cries wolf on every page is worse than no tail read: the
     * first time a chain really is broken, it is one more false alarm in a log nobody trusts.
     */
    @Test
    void aTailPageVerifiesAgainstTheRowJustBelowIt() {
        Chains audit = new Chains(chain(5));

        ReadAuditChainUseCase.AuditTail tail = new ReadAuditChainUseCase(audit).tail(owner, TENANT, Long.MAX_VALUE, 3);

        assertEquals(List.of(5L, 4L, 3L), seqs(tail));
        assertTrue(tail.intact(), "the anchor came from row two, which is what makes these three verifiable");
        assertEquals(4, audit.lastBeforeLimit, "the page asked for three rows and got four: one is the anchor");
    }

    @Test
    void aTailThatReachesTheBeginningSaysSoAndVerifiesFromTheGenesis() {
        Chains audit = new Chains(chain(3));

        ReadAuditChainUseCase.AuditTail tail = new ReadAuditChainUseCase(audit).tail(owner, TENANT, Long.MAX_VALUE, 5);

        assertEquals(List.of(3L, 2L, 1L), seqs(tail));
        assertFalse(tail.hasOlder(), "nothing was left under the page, so there is no older page to ask for");
        assertTrue(tail.intact(), "and the bottom of this one is the genesis, which is checkable");
    }

    /**
     * No anchor row and a bottom that is not the genesis can only mean rows are missing below — the port has no
     * delete, so that is a hand in the database or a bug in this class. Either way the answer is a number, not
     * a quiet {@code intact}.
     */
    @Test
    void aMissingRowBelowTheTailIsReportedRatherThanCalledIntact() {
        Chains audit = new Chains(chain(TENANT, 2, 2));

        ReadAuditChainUseCase.AuditTail tail = new ReadAuditChainUseCase(audit).tail(owner, TENANT, Long.MAX_VALUE, 5);

        assertEquals(List.of(4L, 3L), seqs(tail), "the two rows that are there still come back");
        assertFalse(tail.hasOlder());
        assertEquals(3L, tail.brokenAtSeq(), "row three claims a predecessor that the store did not have");
    }

    @Test
    void aRewrittenEventInsideTheTailIsReportedAtItsOwnSequence() {
        List<AuditChainEntry> entries = new ArrayList<>(chain(5));
        AuditChainEntry tampered = entries.get(3);
        AuditEvent rewritten = new AuditEvent(
                tampered.event().id(),
                tampered.event().tenant(),
                tampered.event().actor(),
                tampered.event().action(),
                tampered.event().target(),
                "the detail was edited",
                tampered.event().occurredAt());
        entries.set(3, new AuditChainEntry(tampered.seq(), rewritten, tampered.hash(), tampered.prevHash()));

        ReadAuditChainUseCase.AuditTail tail =
                new ReadAuditChainUseCase(new Chains(entries)).tail(owner, TENANT, Long.MAX_VALUE, 3);

        assertEquals(
                4L,
                tail.brokenAtSeq(),
                "the fourth row no longer matches the hash it was written under, and the tail says which");
        assertFalse(tail.intact());
    }

    @Test
    void beforeSeqIsTheCursorBackwardsAndExcludesTheRowItNames() {
        Chains audit = new Chains(chain(6));

        ReadAuditChainUseCase.AuditTail secondPage = new ReadAuditChainUseCase(audit).tail(owner, TENANT, 4, 2);

        assertEquals(List.of(3L, 2L), seqs(secondPage), "the caller holds row four, so it asked for what is older");
        assertTrue(secondPage.hasOlder(), "row one is still down there");
        assertTrue(secondPage.intact(), "anchored on row four's hash, which the caller already has");

        assertEquals(
                List.of(),
                seqs(new ReadAuditChainUseCase(audit).tail(owner, TENANT, 1, 3)),
                "there is nothing before the first event, and asking does not invent one");
    }

    @Test
    void anObserverReadsTheTailWithTheSameGrantItAlreadyHad() {
        ReadAuditChainUseCase readChain = new ReadAuditChainUseCase(new Chains(chain(2)));

        assertEquals(
                List.of(2L, 1L),
                seqs(readChain.tail(
                        new Principal("watcher", TENANT, Set.of(Role.OBSERVER)), TENANT, Long.MAX_VALUE, 2)),
                "the tail is the same rows in the other direction — a new route must not quietly become "
                        + "an owner-only view of a chain the observer could already read whole");

        assertThrows(IllegalArgumentException.class, () -> readChain.tail(owner, TENANT, Long.MAX_VALUE, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> readChain.tail(owner, TENANT, Long.MAX_VALUE, ReadAuditChainUseCase.MAX_PAGE + 1));
    }

    @Test
    void aPrincipalWithoutTheGrantCannotAskForTheTail() {
        Principal nobody = new Principal("anonymous", TENANT, Set.of());

        assertThrows(
                AuthorizationException.class,
                () -> new ReadAuditChainUseCase(new Chains(chain(3))).tail(nobody, TENANT, Long.MAX_VALUE, 3));
    }

    /**
     * The asymmetry this slice is fixing, kept as an assertion so it cannot be "fixed" by making both flags
     * mean the same thing. The forward read can only infer that there is more — a full page is the best signal
     * it has — so on a chain of exactly four it reports more when there is none. The tail knows, because it
     * looked for the row and either found it or did not.
     */
    @Test
    void theForwardPageOverClaimsWhileTheTailPageKnows() {
        Chains audit = new Chains(chain(4));
        ReadAuditChainUseCase readChain = new ReadAuditChainUseCase(audit);

        ReadAuditChainUseCase.AuditReading forward = readChain.read(owner, TENANT, 0, 4);
        assertEquals(List.of(1L, 2L, 3L, 4L), seqs(forward));
        assertTrue(forward.possiblyMore(), "the page is full, and that is all this flag can know");

        ReadAuditChainUseCase.AuditTail tail = readChain.tail(owner, TENANT, Long.MAX_VALUE, 4);
        assertEquals(4, tail.entries().size());
        assertFalse(tail.hasOlder(), "the tail probed one row past its own last entry and found nothing");
    }

    private static List<Long> seqs(ReadAuditChainUseCase.AuditTail tail) {
        return tail.entries().stream().map(AuditChainEntry::seq).toList();
    }

    private static List<Long> seqs(ReadAuditChainUseCase.AuditReading reading) {
        return reading.entries().stream().map(AuditChainEntry::seq).toList();
    }

    /** A chain that starts at {@code firstSeq + 1}, so a fixture can be made with rows missing below it. */
    private static List<AuditChainEntry> chain(TenantId tenant, int firstSeq, int length) {
        List<AuditChainEntry> entries = new ArrayList<>();
        String previous = firstSeq == 0
                ? AuditChain.GENESIS
                : AuditChain.hashOf(
                        firstSeq,
                        AuditEvent.of(
                                tenant,
                                "operator",
                                "test.event",
                                "target/" + firstSeq,
                                "detail " + firstSeq,
                                AT.plusSeconds(firstSeq)),
                        AuditChain.GENESIS);

        for (int i = 1; i <= length; i++) {
            long seq = firstSeq + i;
            AuditEvent event = AuditEvent.of(
                    tenant, "operator", "test.event", "target/" + seq, "detail " + seq, AT.plusSeconds(seq));
            String hash = AuditChain.hashOf(seq, event, previous);
            entries.add(new AuditChainEntry(seq, event, hash, previous));
            previous = hash;
        }
        return entries;
    }

    private static List<AuditChainEntry> chain(int length) {
        return chain(TENANT, 0, length);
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
