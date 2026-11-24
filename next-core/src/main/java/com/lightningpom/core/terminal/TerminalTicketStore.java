package com.lightningpom.core.terminal;

import java.time.Instant;
import java.util.Optional;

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
}
