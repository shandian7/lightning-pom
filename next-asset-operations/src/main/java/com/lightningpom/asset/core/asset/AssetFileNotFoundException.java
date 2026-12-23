package com.lightningpom.asset.core.asset;

/**
 * The remote host answered that the named path does not exist. It is a fact from the host, not a platform
 * refusal, so the HTTP surface answers 404 with the same code it uses for a missing row.
 */
public class AssetFileNotFoundException extends RuntimeException {

    public AssetFileNotFoundException(String message) {
        super(message);
    }
}
