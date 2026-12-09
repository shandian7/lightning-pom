package com.lightningpom.core.terminal;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The one-time ticket a terminal WebSocket presents.
 *
 * <p>{@link #consume} is the whole single-use promise: it returns the row to exactly one caller and never
 * again. A ticket that is expired, already consumed, or never existed is the same empty answer, because the
 * browser cannot act on the difference and the operator should not learn which one they held.
 */
public interface TerminalTicketStore {

    void create(TerminalTicket ticket);

    Optional<TerminalTicket> consume(String tokenDigest, Instant now);

    /**
     * Drops every unconsumed ticket for one asset. The WebSocket handshake re-checks that the asset still
     * exists before opening a shell, so an orphan ticket cannot become a session, but leaving the rows behind
     * keeps a deleted asset's digests live until their own expiry. The asset's delete clears them with the row.
     */
    default void deleteForAsset(TenantId tenant, UUID assetId) {}
}
