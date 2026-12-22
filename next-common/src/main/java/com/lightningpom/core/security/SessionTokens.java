package com.lightningpom.core.security;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * The random token that ties a browser session to a registry row.
 *
 * <p>Deliberately not the container's session id: {@code request.changeSessionId()} is called on login and on
 * every tenant switch, and a registry keyed by that id would have to be rewritten at each of those points. A
 * token kept in the session survives both rotations, so the registry row only ever changes its tenant.
 *
 * <p>The token itself never reaches the database. The row keeps {@link #digestOf} - the same discipline the
 * terminal ticket and the enrollment code use, and for the same reason: a table an operator can read must not
 * hold a credential that opens a session.
 */
public final class SessionTokens {

    /** The session attribute both ends read. One spelling, so login, the filter and logout cannot disagree. */
    public static final String ATTRIBUTE = "lightningpom.operator.session";

    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private SessionTokens() {}

    public static String mint() {
        byte[] token = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(token);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
    }

    public static String digestOf(String token) {
        return Digests.sha256Hex(token);
    }
}
