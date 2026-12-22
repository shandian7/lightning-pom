package com.lightningpom.identity.core.identity;

/** Raised when the deployment has no usable MFA key. It is never a reason to skip the second factor. */
public class MfaUnavailableException extends RuntimeException {

    public MfaUnavailableException(String message) {
        super(message);
    }

    public MfaUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
