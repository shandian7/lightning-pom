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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;

/**
 * The tenant's audit trail as one time-ordered trajectory across services.
 *
 * <p>There is no longer a global sequence number: each service owns its own chain and its own sequence,
 * so a single page read from one chain is not the tenant's history. This read lays every chain out by
 * occurrence time and returns the newest rows. Integrity is deliberately not claimed here - a row's hash
 * links to its predecessor within one service, so a time-ordered merge has no single chain to verify.
 * {@link VerifyAuditChainUseCase} is the one that verifies each service chain and reports a verdict.
 *
 * <p>Row scoping still applies: an operator restricted to SELF or a few row ids only sees those rows,
 * exactly as on a single-chain read.
 */
public final class ReadTenantTrailUseCase {

    public static final int MAX_PAGE = ReadAuditChainLimit.MAX;

    private final AuditChainQuery audit;

    public ReadTenantTrailUseCase(AuditChainQuery audit) {
        this.audit = audit;
    }

    public TrailReading read(Principal caller, TenantId tenant, int limit) {
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_AUDIT, ResourceType.AUDIT_EVENT, tenant);
        if (limit <= 0 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE);
        }
        List<AuditChainEntry> entries = audit.tenantTrail(tenant, limit).stream()
                .filter(entry -> scope.allows(entry.event().id(), null, caller.id()))
                .toList();
        return new TrailReading(entries);
    }

    /** The page ceiling is shared with the single-chain read so the two audit views cannot drift. */
    private static final class ReadAuditChainLimit {
        static final int MAX = com.lightningpom.core.usecase.ReadAuditChainUseCase.MAX_PAGE;
    }

    public record TrailReading(List<AuditChainEntry> entries) {}
}
