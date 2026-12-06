package com.lightningpom.core.port;

import com.lightningpom.core.TenantId;

/** Ends the live command sockets of every agent in a tenant. Deliveries with an agent transport implement it;
 *  the control plane adapters are the only caller-facing answer, used when a tenant is suspended. */
@FunctionalInterface
public interface AgentSessionCloser {

    /** Closes each active (and pending) agent session standing in {@code tenant}, with the given reason. */
    void closeTenant(TenantId tenant, String reason);
}
