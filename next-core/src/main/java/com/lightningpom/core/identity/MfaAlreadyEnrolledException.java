package com.lightningpom.core.identity;

/** The account already has a confirmed registration, so there is nothing to begin. */
public class MfaAlreadyEnrolledException extends RuntimeException {

    public MfaAlreadyEnrolledException() {
        super("this account already has a confirmed authenticator; reset it before enrolling a new one");
    }
}
