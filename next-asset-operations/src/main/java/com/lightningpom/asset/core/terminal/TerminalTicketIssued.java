package com.lightningpom.asset.core.terminal;

import java.time.Instant;

/** What the ticket endpoint answers: the token, its expiry, and the path the WebSocket opens. */
public record TerminalTicketIssued(String ticket, Instant expiresAt) {}
