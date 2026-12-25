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

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.terminal.HostKeyUnpinnedException;
import com.lightningpom.asset.core.terminal.TerminalCapacity;
import com.lightningpom.asset.core.terminal.TerminalCapacityException;
import com.lightningpom.asset.core.terminal.TerminalTicket;
import com.lightningpom.asset.core.terminal.TerminalTicketIssued;
import com.lightningpom.asset.core.terminal.TerminalTicketStore;
import com.lightningpom.asset.core.terminal.TerminalToken;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Mints the one-time ticket a terminal WebSocket presents.
 *
 * <p>Three checks happen before a token exists, and each is a refusal the operator can act on: the role
 * ({@code OPEN_TERMINAL}), the asset belongs to this tenant and has a pinned host key, and this instance has a
 * free slot. The ticket is not an audit event - the session's open and close are, because a ticket that is
 * never presented never became anything.
 */
public final class IssueTerminalTicketUseCase {

    /**
     * How many unopened tickets one account may hold at once. The terminal's own registry already bounds
     * concurrent shells, but a ticket that is never presented leaves a live digest behind until its expiry;
     * a browser opens one per tab, so ten is already more than a person at work produces and still small
     * enough that a loop cannot fill the table.
     */
    public static final int MAX_OUTSTANDING_TICKETS = 10;

    private final AssetStore assets;
    private final TerminalTicketStore tickets;
    private final TerminalCapacity capacity;

    public IssueTerminalTicketUseCase(AssetStore assets, TerminalTicketStore tickets, TerminalCapacity capacity) {
        this.assets = assets;
        this.tickets = tickets;
        this.capacity = capacity;
    }

    public TerminalTicketIssued issue(
            Principal caller, UUID assetId, Duration timeToLive, String sessionDigest, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.OPEN_TERMINAL, caller.tenant());
        if (timeToLive == null || timeToLive.isZero() || timeToLive.isNegative()) {
            throw new IllegalArgumentException("a terminal ticket needs a positive lifetime");
        }
        Asset asset = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.OPEN_TERMINAL, ResourceType.ASSET, caller.tenant(), asset.id(), asset.createdBy());
        if (asset.hostKeyFingerprint() == null) {
            throw new HostKeyUnpinnedException(
                    "this asset has no pinned host key yet; probe it once before" + " opening a terminal");
        }
        if (!capacity.hasRoom(caller.tenant(), caller.id())) {
            throw new TerminalCapacityException("no terminal slot is free for this account on this instance");
        }
        // The registry counts open shells on this instance; this counts unopened tickets in the table, which is
        // the half a caller can pile up without ever opening a socket. Checked here so the refusal costs
        // nothing and no digest is minted.
        if (tickets.liveCount(caller.tenant(), caller.id(), now) >= MAX_OUTSTANDING_TICKETS) {
            throw new TerminalCapacityException("too many unopened terminal tickets for this account;"
                    + " open or wait out the ones already issued before asking for another");
        }
        String token = TerminalToken.generate();
        Instant expiresAt = now.plus(timeToLive);
        tickets.create(new TerminalTicket(
                TerminalToken.digest(token), caller.tenant(), caller.id(), assetId, expiresAt, now, sessionDigest));
        return new TerminalTicketIssued(token, expiresAt);
    }
}
