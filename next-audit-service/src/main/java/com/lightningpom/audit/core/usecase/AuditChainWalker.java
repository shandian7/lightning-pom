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
package com.lightningpom.audit.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditChainQuery;
import java.util.List;
import java.util.function.Predicate;

/**
 * The page loop that walks a tenant's audit chain from its oldest end.
 *
 * <p>The shared kernel keeps the same walk for the reads it serves itself, but it is not visible across a
 * module boundary, so this service carries the half it needs: verification walks every service's chain in
 * order, and it wants to know whether it reached the beginning of each one.
 *
 * <p>{@code complete} keeps its exact meaning: {@code true} only when the walk looked at a short page - so it
 * reached the beginning - or at an empty page; {@code false} when it stopped because a caller's own bound or
 * the walked-row cap was reached on a full page, which says older rows exist but were not read. A walk that
 * stops on a full page whose last row is the chain's last row therefore reports {@code false}.
 *
 * <p>The visitor runs after the page is fetched and before the cursor moves, exactly where the loop did its
 * work; it returns true when its own bound is satisfied and older rows are no longer wanted.
 */
final class AuditChainWalker {

    /** One walk: the chain rows looked at, and whether the beginning of the chain was reached. */
    record Walk(long eventsRead, boolean complete) {}

    private AuditChainWalker() {}

    /**
     * Walks one service's chain from its oldest end; {@code visitor} returns true when older rows are no
     * longer wanted.
     */
    static Walk forward(
            AuditChainQuery audit,
            String service,
            TenantId tenant,
            int pageSize,
            long maxEvents,
            Predicate<List<AuditChainEntry>> visitor) {
        long afterSeq = 0;
        long eventsRead = 0;
        while (true) {
            List<AuditChainEntry> page = audit.chainAfter(service, tenant, afterSeq, pageSize);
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
}
