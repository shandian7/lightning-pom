package com.lightningpom.asset.core.asset;

/** The host answered and refused the password or the key. */
public class SshAuthFailedException extends RuntimeException {

    public SshAuthFailedException(String message, Throwable cause) {
        super(message, cause);
    }
}
