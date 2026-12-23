package com.lightningpom.identity.core.identity;

/** No OIDC second-factor challenge is waiting on this session, so there is nothing to verify. */
public final class MfaNotPendingException extends RuntimeException {

    public MfaNotPendingException() {
        super("this session has no second factor waiting to be proved");
    }
}
