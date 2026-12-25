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

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Publishes witnesses for a tenant's chain and checks the chain against the newest one.
 *
 * <p>{@code VerifyAuditChainUseCase} answers "is every link intact from the first row to the last". That is a
 * weaker question than an auditor asks, because a rewrite that recomputes every hash after the edit passes it:
 * the links are consistent, the history is not. The anchor is the missing fact - a head the database alone
 * cannot restate - so the comparison here is not link against link but <em>chain against witness</em>.
 *
 * <p>Both refusals are deliberate. Publishing a head that sits behind the last anchor would quietly legitimise
 * a truncation; the keeper raises it instead, and the scheduler logs it as the incident it is. Publishing the
 * same sequence twice with different hashes would do the same for a rewrite, so the sink is asked to refuse it
 * and the keeper does not paper over the refusal.
 *
 * <p>Nothing here decides who may read the trail; this class is called by the anchoring job and by the tests,
 * and it answers about a tenant whose caller already passed {@code READ_AUDIT}. The read-back door for
 * operators is {@code GET /api/v1/audit/health}, which walks the chain rather than comparing anchors.
 */
public final class AuditAnchorKeeper {

    private final AuditRecorder recorder;
    private final AuditAnchorSink sink;

    public AuditAnchorKeeper(AuditRecorder recorder, AuditAnchorSink sink) {
        this.recorder = recorder;
        this.sink = sink;
    }

    /**
     * Records where this tenant's chain currently ends.
     *
     * @return the anchor that was written, or empty when the chain has no rows yet - a tenant that has never
     *     audited anything has no head to witness, and an anchor of the genesis value would be a fact about
     *     nothing
     * @throws IllegalStateException when the head is behind the last anchor (rows were removed) or the sink
     *     refused the value as contradicting what it holds
     */
    public Optional<AuditAnchor> publish(TenantId tenant, Instant now) {
        List<AuditChainEntry> head = recorder.chainBefore(tenant, Long.MAX_VALUE, 1);
        if (head.isEmpty()) {
            return Optional.empty();
        }
        AuditChainEntry newest = head.getFirst();
        Optional<AuditAnchor> previous = sink.latest(tenant);
        if (previous.isPresent() && newest.seq() < previous.get().seq()) {
            throw new IllegalStateException("tenant " + tenant + " ends at sequence " + newest.seq()
                    + " but the last anchor recorded " + previous.get().seq()
                    + "; the chain is shorter than it was, which is an incident and not a head to publish");
        }
        AuditAnchor anchor = new AuditAnchor(tenant, newest.seq(), newest.hash(), now);
        sink.publish(anchor);
        return Optional.of(anchor);
    }

    /**
     * Walks the chain up to the newest anchor and compares the two readings of the same sequence.
     *
     * <p>The walk stops at the anchor, so rows appended after it are not this call's business: they are what the
     * next anchor will witness. A chain that verifies link by link but hashes differently at the anchored
     * sequence has been rewritten consistently - the case a chain alone can never detect.
     */
    public AnchorVerdict verify(TenantId tenant, int pageSize) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        long headSeq = headSequence(tenant);
        Optional<AuditAnchor> newest = sink.latest(tenant);
        if (newest.isEmpty()) {
            return new AnchorVerdict(tenant, 0, headSeq, "no anchor has been published for this tenant");
        }
        AuditAnchor anchor = newest.get();
        if (headSeq < anchor.seq()) {
            return new AnchorVerdict(
                    tenant,
                    anchor.seq(),
                    headSeq,
                    "the chain ends at " + headSeq + " but was anchored at " + anchor.seq()
                            + ": rows were removed after the anchor was taken");
        }

        long after = 0;
        String previous = AuditChain.GENESIS;
        String hashAtAnchor = AuditChain.GENESIS;
        while (after < anchor.seq()) {
            int limit = (int) Math.min(pageSize, anchor.seq() - after);
            List<AuditChainEntry> page = recorder.chainAfter(tenant, after, limit);
            if (page.isEmpty()) {
                return new AnchorVerdict(
                        tenant,
                        anchor.seq(),
                        headSeq,
                        "the chain stops at " + after + ", before the anchored sequence " + anchor.seq());
            }
            OptionalLong violation = AuditChain.firstViolationAfter(page, previous);
            if (violation.isPresent()) {
                return new AnchorVerdict(
                        tenant,
                        anchor.seq(),
                        headSeq,
                        "entry " + violation.getAsLong() + " no longer matches its own hash or its predecessor");
            }
            AuditChainEntry last = page.getLast();
            after = last.seq();
            previous = last.hash();
            if (after >= anchor.seq()) {
                hashAtAnchor = last.hash();
            }
        }

        if (!hashAtAnchor.equals(anchor.hash())) {
            return new AnchorVerdict(
                    tenant,
                    anchor.seq(),
                    headSeq,
                    "the row at sequence " + anchor.seq() + " hashes to " + hashAtAnchor
                            + " and the anchor recorded " + anchor.hash()
                            + ": the history was rewritten and its links recomputed");
        }
        return new AnchorVerdict(tenant, anchor.seq(), headSeq, null);
    }

    private long headSequence(TenantId tenant) {
        List<AuditChainEntry> head = recorder.chainBefore(tenant, Long.MAX_VALUE, 1);
        return head.isEmpty() ? 0 : head.getFirst().seq();
    }

    /**
     * What the comparison found. {@code problem} is null only when the chain and its newest anchor agree at the
     * anchored sequence; every other answer names the disagreement rather than reducing it to a boolean, because
     * "not intact" is not something an operator can act on.
     */
    public record AnchorVerdict(TenantId tenant, long anchoredSeq, long headSeq, String problem) {

        public boolean intact() {
            return problem == null;
        }

        public boolean anchored() {
            return anchoredSeq > 0;
        }
    }
}
