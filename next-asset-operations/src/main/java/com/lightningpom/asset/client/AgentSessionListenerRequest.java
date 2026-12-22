package com.lightningpom.asset.client;

/**
 * The body of one listener registration: the address the broker calls back on.
 *
 * <p>A listener cannot be asked for over a request and answered over the same request, so the caller states
 * where the news should arrive and the broker keeps that address.
 */
public record AgentSessionListenerRequest(String callbackUrl) {}
