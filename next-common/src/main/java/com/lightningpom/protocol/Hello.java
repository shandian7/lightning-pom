package com.lightningpom.protocol;

import java.util.List;

/**
 * First frame an agent sends after opening its outbound session. The public key is the raw Ed25519
 * subject public key; the server never receives a password or a long-lived token.
 */
public record Hello(
        ProtocolVersion protocolVersion,
        String agentName,
        OpaqueBytes publicKey,
        String agentVersion,
        List<String> capabilities) {

    public Hello {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
    }
}
