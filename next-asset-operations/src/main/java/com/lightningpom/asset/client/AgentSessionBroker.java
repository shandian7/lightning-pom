package com.lightningpom.asset.client;

import com.lightningpom.controlplane.session.ServiceSessionListener;

/**
 * Where this service's service-domain hooks are registered.
 *
 * <p>The agent session broker belongs to the access-gateway service, which owns the socket and the handshake.
 * This service keeps the mirror that catches an agent's definitions up when it authenticates, so it needs a
 * way to hand that mirror to the broker - and a port both sides name the same way, because the broker is not
 * in this process.
 */
public interface AgentSessionBroker {

    /**
     * Wires the service-domain reconcile/mirror hooks; unset, the broker neither reconciles nor mirrors.
     */
    void serviceListener(ServiceSessionListener listener);
}
