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
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditChainQuery;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;
import java.util.OptionalLong;

/**
 * Walks every service's chain for a tenant and reports the first entry that no longer verifies.
 *
 * <p>Since the split there is no single global order for a tenant: each service owns its own sequence
 * and its own head. Verifying only one chain would answer "intact" while another service's chain had
 * been rewritten, so the walk visits each chain that has rows for this tenant and folds their verdicts
 * together. The trajectory an operator reads is those chains laid out by time; the integrity verdict is
 * per chain, because a row's hash only links to its predecessor within one service.
 *
 * <p>The walk is capped per chain, and the result says so rather than quietly claiming completeness: an operator
 * who wants the whole of an enormous trail raises the cap or runs the check in a job. Hashing 50 000
 * entries is tens of milliseconds, so this is a request, not a batch job.
 */
public final class VerifyAuditChainUseCase {

    private final AuditChainQuery audit;
    private final int pageSize;
    private final long maxEvents;

    public VerifyAuditChainUseCase(AuditChainQuery audit, int pageSize, long maxEvents) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        this.audit = audit;
        this.pageSize = pageSize;
        this.maxEvents = maxEvents;
    }

    /**
     * Compatibility for a single-service recorder: verifies the one chain it holds as the legacy service.
     * Kept because a faked {@link AuditRecorder} is the natural fixture for a chain test, and it has no
     * cross-service view to offer.
     */
    public VerifyAuditChainUseCase(AuditRecorder audit, int pageSize, long maxEvents) {
        this(new SingleServiceQuery(audit), pageSize, maxEvents);
    }

    private static final class SingleServiceQuery implements AuditChainQuery {
        private final AuditRecorder audit;

        SingleServiceQuery(AuditRecorder audit) {
            this.audit = audit;
        }

        @Override
        public List<String> services(TenantId tenant) {
            return List.of(AuditChain.LEGACY_SERVICE);
        }

        @Override
        public List<AuditChainEntry> chainAfter(String service, TenantId tenant, long seq, int limit) {
            return audit.chainAfter(tenant, seq, limit);
        }

        @Override
        public List<AuditChainEntry> chainBefore(String service, TenantId tenant, long seq, int limit) {
            return audit.chainBefore(tenant, seq, limit);
        }

        @Override
        public List<AuditChainEntry> tenantTrail(TenantId tenant, int limit) {
            return audit.chainBefore(tenant, Long.MAX_VALUE, limit);
        }
    }

    public AuditHealth verify(Principal caller, TenantId tenant) {
        // READ_AUDIT is declared row-scoped in the action catalog. Verifying a chain is stricter than reading
        // a page of it: the hashes link every row, so a caller restricted to SELF or to a few row ids would be
        // asked to believe a "chain intact" verdict about rows they cannot see. Require the tenant-wide
        // reading the whole walk actually needs, rather than the action-level grant the catalog alone gives.
        var scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_AUDIT, ResourceType.AUDIT_EVENT, tenant);
        if (!scope.tenantWide()) {
            throw new AuthorizationException("verifying the audit chain needs tenant-wide READ_AUDIT");
        }

        long events = 0;
        Long brokenAtSeq = null;
        boolean complete = true;
        for (String service : audit.services(tenant)) {
            String[] previous = {AuditChain.GENESIS};
            Long[] broken = {null};
            AuditChainWalker.Walk walk = AuditChainWalker.forward(audit, service, tenant, pageSize, maxEvents, page -> {
                OptionalLong violation = AuditChain.firstViolationAfter(page, previous[0]);
                if (broken[0] == null && violation.isPresent()) {
                    broken[0] = violation.getAsLong();
                }
                previous[0] = page.getLast().hash();
                return false;
            });
            events += walk.eventsRead();
            if (brokenAtSeq == null && broken[0] != null) {
                brokenAtSeq = broken[0];
            }
            complete &= walk.complete();
        }

        return new AuditHealth(events, brokenAtSeq, complete);
    }

    public record AuditHealth(long events, Long brokenAtSeq, boolean complete) {

        public boolean intact() {
            return brokenAtSeq == null;
        }
    }
}
