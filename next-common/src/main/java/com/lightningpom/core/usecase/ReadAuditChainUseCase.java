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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * Hands the audit trail to a caller and says whether it still verifies.
 *
 * <p>The rehashing happens here rather than trusting the stored hashes: the point of the chain is that
 * whoever reads it recomputes it, so a database edit that also rewrote a {@code hash} column would be
 * caught by the mismatch with its predecessor.
 *
 * <p>A partial read reports what it could not see. {@code afterSeq} is a cursor, so a caller paging
 * through a long trail gets a verdict on the pages it read and must not read {@code intact} as a claim
 * about the whole chain.
 *
 * <p>This reader is the platform's one registered exception to {@link com.lightningpom.core.page.PageRequest}'s
 * page size, and the reason is written down rather than assumed: see {@link #MAX_PAGE}.
 */
public final class ReadAuditChainUseCase {

    /**
     * The audit chain's own page ceiling, and the platform's one registered exception to
     * {@link com.lightningpom.core.page.PageRequest}'s size bound.
     *
     * <p><b>Why this read is not {@code PageRequest}.</b> An audit read is a cursor, not an offset. The caller
     * asks for "the events after sequence N" and the answer is the next events in the chain's own order; a page
     * number would mean "skip N events", which is a different question, and one that cannot be answered while
     * the chain is still being written. The cursor also has to say whether more is behind it, which an exact
     * page count cannot: the chain grows, so a page count is true only for the moment it was read.
     *
     * <p>The ceiling is therefore this number and not {@code PageRequest.MAX_SIZE}. What is shared with every
     * other read is the policy rather than the number: a limit past the ceiling is refused, never capped,
     * because a capped answer to "give me 5000" is the same lie as an unbounded one. Five hundred events is
     * what one page of a chain is worth, and a caller that wants more asks for the next page with the cursor it
     * has just been given.
     */
    public static final int MAX_PAGE = 500;

    private final AuditRecorder audit;

    public ReadAuditChainUseCase(AuditRecorder audit) {
        this.audit = audit;
    }

    public AuditReading read(Principal caller, TenantId tenant, long afterSeq, int limit) {
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_AUDIT, ResourceType.AUDIT_EVENT, tenant);

        if (limit <= 0 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE);
        }

        AuditChainWalker.ForwardPage page = AuditChainWalker.ForwardPage.after(audit, tenant, afterSeq, limit);
        OptionalLong violation = AuditChain.firstViolation(page.entries());
        Long brokenAtSeq = violation.isPresent() ? violation.getAsLong() : null;

        return new AuditReading(
                page.entries().stream()
                        .filter(entry -> inScope(scope, entry, caller))
                        .toList(),
                brokenAtSeq,
                page.possiblyMore());
    }

    public record AuditReading(List<AuditChainEntry> entries, Long brokenAtSeq, boolean possiblyMore) {

        public boolean intact() {
            return brokenAtSeq == null;
        }
    }

    /**
     * The last {@code limit} events before {@code beforeSeq}, newest first — the page an operator actually
     * wants, in one read instead of one read per page skipped.
     *
     * <p><b>The page fetches one row more than it returns, and that row does two jobs.</b> A chain link is
     * only verifiable against its predecessor, so a back-to-front page has no anchor at its bottom end and
     * would have to either claim {@code intact} about links it never checked or refuse to verify anything.
     * The extra older row is the predecessor: it is dropped from the result and used as the starting hash.
     * The same row is also the exact answer to "is there anything older" — unlike {@code possiblyMore} above,
     * which infers that from a page that merely looks full.
     *
     * <p><b>When there is no extra row, the page claims to reach the beginning of the chain, and that claim is
     * checked rather than assumed.</b> Anchoring at the genesis means an event whose {@code prevHash} is not
     * the genesis — a chain with rows missing below it — is reported broken at its own sequence number. Deleting
     * from this table is not possible through any port, so a hole here is either a hand in the database or a
     * bug in this class, and both are worth a red assertion rather than a quiet {@code intact}.
     *
     * <p>The verification itself runs front-to-back on the reversed page: {@code AuditChain} walks a chain in
     * the direction its hashes were made, and the order the caller gets back is a presentation decision, not
     * an input to the check.
     */
    public AuditTail tail(Principal caller, TenantId tenant, long beforeSeq, int limit) {
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_AUDIT, ResourceType.AUDIT_EVENT, tenant);

        if (limit <= 0 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE);
        }

        AuditChainWalker.BackwardPage page = AuditChainWalker.BackwardPage.before(audit, tenant, beforeSeq, limit);

        List<AuditChainEntry> ascending = new ArrayList<>(page.entries()).reversed();
        OptionalLong violation = AuditChain.firstViolationAfter(ascending, page.anchor());
        Long brokenAtSeq = violation.isPresent() ? violation.getAsLong() : null;

        return new AuditTail(
                page.entries().stream()
                        .filter(entry -> inScope(scope, entry, caller))
                        .toList(),
                brokenAtSeq,
                page.hasOlder());
    }

    private static boolean inScope(ResolvedScope scope, AuditChainEntry entry, Principal caller) {
        return scope.allows(entry.event().id(), null, caller.id());
    }

    /**
     * {@code entries} is newest first — the order the caller asked for by asking for the tail.
     */
    public record AuditTail(List<AuditChainEntry> entries, Long brokenAtSeq, boolean hasOlder) {

        public boolean intact() {
            return brokenAtSeq == null;
        }
    }
}
