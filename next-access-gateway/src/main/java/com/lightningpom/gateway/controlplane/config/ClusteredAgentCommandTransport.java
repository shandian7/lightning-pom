package com.lightningpom.gateway.controlplane.config;

import com.lightningpom.gateway.controlplane.session.ClusteredCommandGateway;

/**
 * The command gateway a clustered deployment drives its agents through.
 *
 * <p>It wraps the local transport, so a command either runs on this instance or is claimed by another one.
 */
public record ClusteredAgentCommandTransport(ClusteredCommandGateway gateway) {}
