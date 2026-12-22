package com.lightningpom.asset.core.asset;

/** The stored private key could not be parsed, or its passphrase is wrong. */
public class InvalidKeyMaterialException extends RuntimeException {

    public InvalidKeyMaterialException(String message, Throwable cause) {
        super(message, cause);
    }
}
