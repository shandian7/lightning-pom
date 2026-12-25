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
package com.lightningpom.core.observation;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditAnchorKeeper;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The newest anchor comparison this instance made, per tenant.
 *
 * <p>The comparison already happens. {@link AuditAnchorKeeper#verify} walks a tenant's chain against the
 * newest anchor taken outside the database, and the anchoring job logs the answer. A log line is not a
 * fact anybody can ask for: it is gone by the time the question is asked, and the question - "is the trail
 * I am looking at still the trail somebody witnessed?" - is asked months later, by somebody who was not
 * there when it was written. This is where the answer waits until it is asked.
 *
 * <p>One record per tenant, replaced by each new comparison. The newest answer is what an operator means
 * by "the verdict"; keeping the history would let a stale "intact" sit next to a fresh "contradicted" and
 * be read as the current state.
 *
 * <p>The kinds are not one boolean, and the reason is the whole point of the mechanism. "The chain
 * disagrees with the witness" and "there is no witness to disagree with" are different facts, and a
 * deployment that collapses them reports a healthy trail while the trail it holds is a rewrite nobody
 * checked. {@link Kind#INTACT} says the chain still matches the witness; {@link Kind#CONTRADICTED} says it
 * does not, which is an incident; {@link Kind#UNANCHORED} says the comparison ran and found no anchor to
 * compare against; {@link Kind#DISABLED} says this deployment keeps no witnesses at all, so the question
 * cannot even be asked of it; and {@link Kind#UNCOMPARED} says nobody has compared this tenant yet, which
 * is not the same as "there is no anchor" - a process that restarted has forgotten, not discovered.
 *
 * <p>Only the outcomes of real comparisons are stored here. The two answers that describe the deployment
 * rather than a comparison - disabled, and not yet compared - are decided when the answer is asked, from
 * the sink's own flag and from this store's emptiness, because a record of them would be a fact about a
 * moment rather than about the chain.
 *
 * <p>Nothing here reaches a database or a disk. The records are a cache of a comparison somebody else
 * made, and a process that restarts has no verdict until the anchoring job runs again - which is why
 * every reading of this store carries the instant it was taken, so a reader can tell a fresh answer from
 * one left over from before the restart.
 */
public final class AuditAnchorVerdictStore {

    /** What the newest comparison found. These are separate facts, not shades of one. */
    public enum Kind {
        /** The chain still hashes to what the witness recorded at that sequence. */
        INTACT,
        /** The chain no longer matches the witness: a rewrite, a truncation, or a broken link under it. */
        CONTRADICTED,
        /** The comparison ran and found no anchor for this tenant, so there was nothing to compare against. */
        UNANCHORED,
        /** This deployment keeps no anchors, so no chain in it has a witness outside the database. */
        DISABLED,
        /** No comparison has been recorded for this tenant in this instance yet. */
        UNCOMPARED;

        /**
         * The name this kind travels under on the wire and as a metric tag: lower case, and the same word
         * in both places, so an operator reading a dashboard and an operator reading the health answer are
         * reading one vocabulary.
         */
        public String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * One comparison's answer.
     *
     * @param kind what the comparison found
     * @param anchoredSeq the sequence the newest anchor witnessed, zero when there is no anchor
     * @param headSeq the sequence the chain ended at when the comparison ran
     * @param observedAt when the comparison ran; a verdict without this instant cannot be aged
     * @param problem what went wrong, null only when the chain and the witness agree
     */
    public record Verdict(Kind kind, long anchoredSeq, long headSeq, Instant observedAt, String problem) {

        public Verdict {
            if (kind == null) {
                throw new IllegalArgumentException("a verdict says what it found");
            }
            if (observedAt == null) {
                throw new IllegalArgumentException("a verdict says when it was observed");
            }
            if (anchoredSeq < 0 || headSeq < 0) {
                throw new IllegalArgumentException("a sequence is never negative");
            }
        }

        /**
         * The verdict a keeper's answer means, kept here so the two vocabularies cannot drift apart.
         *
         * <p>The keeper answers in the shape it has always answered in - a problem text, or none - and this
         * is where that becomes the answer the health endpoint reports. The middle case is the one a naive
         * reading gets wrong: a keeper verdict that carries no anchor at all is not a contradiction, it is
         * the absence of a witness, and reporting it as a contradiction would page an operator about a
         * tenant that simply has no history yet.
         */
        public static Verdict of(AuditAnchorKeeper.AnchorVerdict verdict, Instant observedAt) {
            Kind kind;
            // The absence of a witness is decided first, because it is the answer that is easiest to get
            // wrong in the order that matters: a keeper verdict with no anchor carries a problem text of
            // its own, so asking "is it intact" first would call a tenant with no witness INTACT - which
            // is exactly the claim this whole mechanism exists to stop making.
            if (!verdict.anchored()) {
                kind = Kind.UNANCHORED;
            } else if (verdict.intact()) {
                kind = Kind.INTACT;
            } else {
                kind = Kind.CONTRADICTED;
            }
            return new Verdict(kind, verdict.anchoredSeq(), verdict.headSeq(), observedAt, verdict.problem());
        }
    }

    private final Map<TenantId, Verdict> verdicts = new ConcurrentHashMap<>();
    private final AtomicReference<Instant> newestObservation = new AtomicReference<>();

    /**
     * Files the newest comparison for one tenant, replacing whatever was there.
     *
     * <p>Replacing rather than appending is what makes the store a current state: a verdict that was
     * true an hour ago is not evidence about now, and keeping it would let a reader answer with the older
     * of two facts.
     */
    public void recordVerdict(TenantId tenant, Verdict verdict) {
        verdicts.put(tenant, verdict);
        newestObservation.updateAndGet(
                seen -> seen == null || verdict.observedAt().isAfter(seen) ? verdict.observedAt() : seen);
    }

    /** The newest comparison for one tenant, or empty when this instance has not compared it. */
    public Optional<Verdict> latestVerdict(TenantId tenant) {
        return Optional.ofNullable(verdicts.get(tenant));
    }

    /**
     * When the newest comparison anywhere in this instance was taken.
     *
     * <p>The anchoring job walks every tenant, so the newest comparison answers "when did this instance
     * last look", which is the question a stale verdict raises and the question a stopped job raises
     * first.
     */
    public Optional<Instant> newestObservation() {
        return Optional.ofNullable(newestObservation.get());
    }
}
