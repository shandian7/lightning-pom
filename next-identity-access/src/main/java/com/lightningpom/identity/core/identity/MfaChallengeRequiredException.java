package com.lightningpom.identity.core.identity;

/** The password was accepted but the account is enrolled, so the login needs a code from the authenticator. */
public class MfaChallengeRequiredException extends RuntimeException {

    public MfaChallengeRequiredException() {
        super("this account is protected by a one-time code; submit the six-digit code from its authenticator");
    }
}
