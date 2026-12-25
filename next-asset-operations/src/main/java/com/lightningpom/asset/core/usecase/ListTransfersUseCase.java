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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;
import java.util.UUID;

/**
 * What one machine's transfers look like to the tenant that owns them.
 *
 * <p>The read side of the ledger, which is the half that makes writing it worth anything: a row nobody can
 * look at is bookkeeping for its own sake. It is also the reason {@code IN_FLIGHT} has to be honest — an
 * operator deciding whether to cancel something reads this list first.
 *
 * <p>Like every other read here, this writes nothing into the audit chain. The chain records changes and the
 * people who made them; the pull exception is recorded because content leaves the boundary, and asking
 * "what is moving" moves nothing.
 *
 * <p>An unknown or never-used agent answers with an empty list rather than a 404: the ledger has no opinion
 * about whether an id is real, and making this endpoint a probe for "does that agent exist" would leak
 * exactly what the 503-vs-404 rule in the exception handler exists to protect.
 */
public final class ListTransfersUseCase {

    /**
     * The widest page this read answers. The ledger keeps one row per transfer and the answer is a screen, so a
     * larger number only asks the store to build a body nobody reads; the HTTP route has always refused one, and
     * the ceiling belongs on the use case now that other callers reach it.
     */
    public static final int MAX_PAGE = 200;

    private final TransferLedger ledger;

    public ListTransfersUseCase(TransferLedger ledger) {
        this.ledger = ledger;
    }

    public List<TransferLedger.Transfer> list(Principal caller, TenantId tenant, AgentId agent, int limit) {
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_TRANSFERS, ResourceType.TRANSFER, tenant);

        if (limit <= 0 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE + ", got " + limit);
        }
        return ledger.recent(tenant, agent, limit).stream()
                .filter(transfer -> inScope(scope, transfer.transferId()))
                .toList();
    }

    /** One page of the same ledger; the scope is pushed into the store so the total is the visible count. */
    public PageResult<TransferLedger.Transfer> page(
            Principal caller, TenantId tenant, AgentId agent, PageRequest request) {
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_TRANSFERS, ResourceType.TRANSFER, tenant);
        return ledger.pageRecent(tenant, agent, scope, caller.id(), request);
    }

    /** Transfer ids are opaque strings, so only the CUSTOM form can name one; an unparseable id is not visible. */
    private static boolean inScope(ResolvedScope scope, String transferId) {
        if (scope.tenantWide()) {
            return true;
        }
        if (scope.ids().isEmpty()) {
            return false;
        }
        try {
            return scope.ids().contains(UUID.fromString(transferId));
        } catch (IllegalArgumentException notAUuid) {
            return false;
        }
    }
}
