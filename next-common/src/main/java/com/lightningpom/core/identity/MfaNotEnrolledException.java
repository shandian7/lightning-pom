package com.lightningpom.core.identity;

/** There is no registration for this account, so confirmation or disabling has nothing to act on. */
public class MfaNotEnrolledException extends RuntimeException {

    public MfaNotEnrolledException() {
        super("this account has no authenticator registration");
    }
}
