package com.lightningpom.asset.core.terminal;

import com.lightningpom.core.TenantId;

/**
 * Whether another terminal may be opened, answered per instance in this delivery. It is a port so the ticket
 * use case can refuse before minting a ticket; the WebSocket handler owns the acquire/release pair.
 */
public interface TerminalCapacity {

    boolean hasRoom(TenantId tenant, String userId);
}
