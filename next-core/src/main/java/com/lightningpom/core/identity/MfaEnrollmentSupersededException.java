package com.lightningpom.core.identity;

/** The pending enrollment changed after it was read, so the caller must start again with the new secret. */
public final class MfaEnrollmentSupersededException extends RuntimeException {

    public MfaEnrollmentSupersededException() {
        super("this authenticator enrollment was replaced; begin again and confirm the new secret");
    }
}
