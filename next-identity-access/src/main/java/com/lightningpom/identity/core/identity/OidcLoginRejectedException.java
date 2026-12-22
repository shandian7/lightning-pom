package com.lightningpom.identity.core.identity;

/**
 * Why an otherwise verified external identity could not be turned into a session.
 *
 * <p>The reason is for the server's log, not for the browser: every cause answers the same generic failure, so an
 * attacker cannot tell "no such account" from "disabled" from "bound to somebody else". The distinction is kept
 * because an operator reading the log needs it to fix provisioning.
 */
public final class OidcLoginRejectedException extends RuntimeException {

    public enum Reason {
        /** No local account answered to the external username or email. Provisioning is deliberate. */
        NO_LOCAL_ACCOUNT,
        /** The subject or the account is already bound to the other one; rebinding is never automatic. */
        BINDING_CONFLICT,
        DISABLED,
        /** Authenticated, provisioned, but holding no role anywhere - there is no tenant to open. */
        NO_TENANT
    }

    private final Reason reason;

    public OidcLoginRejectedException(Reason reason) {
        super("OIDC login rejected: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
