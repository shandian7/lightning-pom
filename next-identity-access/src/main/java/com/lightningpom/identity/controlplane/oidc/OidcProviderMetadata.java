package com.lightningpom.identity.controlplane.oidc;

import java.net.URI;
import java.util.Set;

/** The endpoints one discovery document named, after the document's own issuer was checked against the setting. */
public record OidcProviderMetadata(
        String issuer,
        URI authorizationEndpoint,
        URI tokenEndpoint,
        URI jwksUri,
        Set<String> tokenEndpointAuthMethods) {

    public OidcProviderMetadata {
        tokenEndpointAuthMethods = Set.copyOf(tokenEndpointAuthMethods);
    }
}
