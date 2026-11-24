package com.lightningpom.core.usecase;

import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetNotFoundException;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.terminal.HostKeyUnpinnedException;
import com.lightningpom.core.terminal.TerminalCapacity;
import com.lightningpom.core.terminal.TerminalCapacityException;
import com.lightningpom.core.terminal.TerminalTicket;
import com.lightningpom.core.terminal.TerminalTicketIssued;
import com.lightningpom.core.terminal.TerminalTicketStore;
import com.lightningpom.core.terminal.TerminalToken;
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
        String token = TerminalToken.generate();
        Instant expiresAt = now.plus(timeToLive);
        tickets.create(new TerminalTicket(
                TerminalToken.digest(token), caller.tenant(), caller.id(), assetId, expiresAt, now, sessionDigest));
        return new TerminalTicketIssued(token, expiresAt);
    }
}
