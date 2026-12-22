package com.lightningpom.gateway.controlplane.config;

import com.lightningpom.gateway.controlplane.session.WebSocketCommandGateway;

/**
 * The command gateway a standalone deployment drives its agents through.
 *
 * <p>It is a bean of its own so that the clustered transport can wrap it: the cluster's transport needs the
 * local one underneath, and a plain type is what lets both live in one bean graph.
 */
public record LocalAgentCommandTransport(WebSocketCommandGateway gateway) {}
