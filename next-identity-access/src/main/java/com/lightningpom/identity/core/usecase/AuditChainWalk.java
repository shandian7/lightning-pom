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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import java.util.List;
import java.util.function.Predicate;

/**
 * The page loop a whole-chain audit read shares.
 *
 * <p>The kernel keeps a walker of its own, but it is not part of the kernel's published surface: this
 * service reads the chain from both ends - the former-members list walks forward, the account trail walks
 * backward - and needs the same bounds and the same meaning of {@code complete} that the kernel's own
 * readers promise.
 *
 * <p>{@code complete} keeps that exact meaning: {@code true} only when the walk looked at a short page (so it
 * reached the beginning), or an empty page; {@code false} when it stopped because a caller's own bound or the
 * walked-row cap was reached on a full page, which says older rows exist but were not read. A walk that stops
 * on a full page whose last row is the chain's last row therefore reports {@code false}.
 *
 * <p>The visitor runs after the page is fetched and before the cursor moves; a visitor returns true when its
 * own bound is satisfied and older rows are no longer wanted.
 */
final class AuditChainWalk {

    /** One walk: the chain rows looked at, and whether the beginning of the chain was reached. */
    record Walk(long eventsRead, boolean complete) {}

    private AuditChainWalk() {}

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
}
