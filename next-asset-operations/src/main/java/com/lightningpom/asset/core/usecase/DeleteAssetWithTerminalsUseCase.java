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

import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import java.time.Instant;
import java.util.UUID;

/**
 * Removes an asset and closes the terminals this instance holds for it.
 *
 * <p>The two halves belong together because the order matters and the order is not obvious from the outside.
 * The row has to be gone before the shells are closed: a refused delete must not tear down somebody else's
 * terminal, and a deleted asset must not leave this instance holding a credential and a shell behind a screen
 * that no longer lists it. The delete use case decides who may do that; this one performs both steps, so the
 * port that closes the sessions is reached from the layer that carries the authorization rather than from the
 * route that carries the request.
 *
 * <p>The tenant is the caller's own, derived here rather than read out of a row: a session belongs to the
 * tenant that opened it, and the tenant that opened it is the one asking.
 */
public final class DeleteAssetWithTerminalsUseCase {

    /** Why the sessions were closed; the terminal's own audit entry says it. */
    public static final String CLOSE_REASON = "assetDeleted";

    private final DeleteAssetUseCase deleteAsset;
    private final TerminalSessionCloser terminals;
    private final TerminalTicketStore tickets;

    public DeleteAssetWithTerminalsUseCase(
            DeleteAssetUseCase deleteAsset, TerminalSessionCloser terminals, TerminalTicketStore tickets) {
        this.deleteAsset = deleteAsset;
        this.terminals = terminals;
        this.tickets = tickets;
    }

    public void delete(Principal caller, UUID assetId, Instant now) {
        // Asked here as well as inside the delete: closing the sessions is a second act on the caller's tenant,
        // and the check that authorizes it is this class's own business, not the delete's.
        RoleBasedAuthorizer.require(caller, Action.MANAGE_ASSETS, caller.tenant());
        deleteAsset.delete(caller, assetId, now);
        // After the row is gone: the delete has authorized the caller by now, and a refused delete has thrown
        // before this line, so the sessions of an asset nobody could delete are still open. Unconsumed tickets
        // go with the asset too - the handshake would refuse them anyway, but no digest of a deleted asset
        // should stay spendable until its own expiry.
        tickets.deleteForAsset(caller.tenant(), assetId);
        terminals.closeAll(caller.tenant(), assetId, CLOSE_REASON);
    }
}
