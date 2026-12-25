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
import java.util.List;
import java.util.function.Predicate;

/**
 * The page loop and the two page windows every whole-chain audit read shares.
 *
 * <p>Four reads share it: verification and the former-members list walk from the front, the account trail walks
 * from the back, and the chain read serves two single pages. Each carried its own copy of the same bounds - a page
 * size, a walked-row cap, and the rule that a short page is the beginning while a full page at the cap is not the
 * beginning - and "complete" is the word the operations page and the console both promise. One copy of that
 * arithmetic is one place for the promise to be true.
 *
 * <p>{@code complete} keeps its exact old meaning: {@code true} only when the walk looked at a short page (so it
 * reached the beginning), or an empty page; {@code false} when it stopped because a caller's own bound or the
 * walked-row cap was reached on a full page, which says older rows exist but were not read. A walk that stops on a
 * full page whose last row is the chain's last row therefore reports {@code false} - the old code could not tell
 * either, and changing that would need one extra read the callers never made.
 *
 * <p>The visitors run after the page is fetched and before the cursor moves, exactly where the four loops did their
 * work; a visitor returns true when its own bound is satisfied and older rows are no longer wanted.
 *
 * <p>The visitor is a {@link Predicate} rather than a named functional interface of its own: every public method in
 * {@code core.usecase} has to name the caller as its first parameter, and a page visitor's only argument is the page.
 * A JDK type also keeps the "does the caller's own bound stop the walk" question local to the lambda that answers it.
 */
final class AuditChainWalker {

    /** One walk: the chain rows looked at, and whether the beginning of the chain was reached. */
    record Walk(long eventsRead, boolean complete) {}

    private AuditChainWalker() {}

    /**
     * Walks a tenant chain from its oldest end; {@code visitor} returns true when older rows are no longer wanted.
     */
    static Walk forward(
            AuditRecorder audit,
            TenantId tenant,
            int pageSize,
            long maxEvents,
            Predicate<List<AuditChainEntry>> visitor) {
        long afterSeq = 0;
        long eventsRead = 0;
        while (true) {
            List<AuditChainEntry> page = audit.chainAfter(tenant, afterSeq, pageSize);
            if (page.isEmpty()) {
                return new Walk(eventsRead, true);
            }
            boolean stop = visitor.test(page);
            afterSeq = page.getLast().seq();
            eventsRead += page.size();
            if (page.size() < pageSize) {
                return new Walk(eventsRead, true);
            }
            if (stop || eventsRead >= maxEvents) {
                return new Walk(eventsRead, false);
            }
        }
    }

    /**
     * Walks a tenant chain from its newest end; {@code beforeSeq} starts at {@link Long#MAX_VALUE}, and
     * {@code visitor} returns true when older rows are no longer wanted.
     */
    static Walk backward(
            AuditRecorder audit,
            TenantId tenant,
            int pageSize,
            long maxEvents,
            Predicate<List<AuditChainEntry>> visitor) {
        long beforeSeq = Long.MAX_VALUE;
        long eventsRead = 0;
        while (true) {
            List<AuditChainEntry> page = audit.chainBefore(tenant, beforeSeq, pageSize);
            if (page.isEmpty()) {
                return new Walk(eventsRead, true);
            }
            boolean stop = visitor.test(page);
            beforeSeq = page.getLast().seq();
            eventsRead += page.size();
            if (page.size() < pageSize) {
                return new Walk(eventsRead, true);
            }
            if (stop || eventsRead >= maxEvents) {
                return new Walk(eventsRead, false);
            }
        }
    }

    /**
     * The oldest page after a cursor and what a forward read may claim about the rest: a full page is the only
     * signal it has, so it reports "possibly more" even when the page happens to end exactly on the last row.
     */
    record ForwardPage(List<AuditChainEntry> entries, boolean possiblyMore) {

        static ForwardPage after(AuditRecorder audit, TenantId tenant, long afterSeq, int limit) {
            List<AuditChainEntry> entries = audit.chainAfter(tenant, afterSeq, limit);
            return new ForwardPage(entries, entries.size() == limit);
        }
    }

    /**
     * The newest page before a cursor, the hash of the one row below it, and whether the page is known not to reach
     * the beginning.
     *
     * <p>The extra row does two jobs: it is the anchor a back-to-front page needs in order to verify its bottom
     * link - a chain link can only be checked against its predecessor - and its presence or absence is the exact
     * answer to "is there anything older". Without it the page would have to either claim {@code intact} about links
     * it never checked or refuse to verify at all.
     */
    record BackwardPage(List<AuditChainEntry> entries, String anchor, boolean hasOlder) {

        static BackwardPage before(AuditRecorder audit, TenantId tenant, long beforeSeq, int limit) {
            List<AuditChainEntry> fetched = audit.chainBefore(tenant, beforeSeq, limit + 1);
            boolean hasOlder = fetched.size() > limit;
            List<AuditChainEntry> entries = List.copyOf(fetched.subList(0, hasOlder ? limit : fetched.size()));
            String anchor = hasOlder ? fetched.get(limit).hash() : AuditChain.GENESIS;
            return new BackwardPage(entries, anchor, hasOlder);
        }
    }
}
