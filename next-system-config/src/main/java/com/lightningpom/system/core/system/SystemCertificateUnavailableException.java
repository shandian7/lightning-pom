package com.lightningpom.system.core.system;

/** The certificate key is not configured, so the feature is unavailable rather than broken. */
public class SystemCertificateUnavailableException extends RuntimeException {

    public SystemCertificateUnavailableException(String message) {
        super(message);
    }
}
