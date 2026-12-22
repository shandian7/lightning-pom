package com.lightningpom.identity.controlplane.oidc;

/**
 * A refusal from the external issuer's side of the flow: a document that did not parse, a signature that did not
 * verify, a token whose claims contradict the request, a token endpoint that answered with an error.
 *
 * <p>The message is for the server log and deliberately carries no token, code, verifier or client secret. The
 * browser is never shown this message; every cause answers the same generic redirect.
 */
public final class OidcProtocolException extends RuntimeException {

    public OidcProtocolException(String message) {
        super(message);
    }

    public OidcProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
