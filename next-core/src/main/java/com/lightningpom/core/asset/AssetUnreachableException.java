package com.lightningpom.core.asset;

/** No TCP connection to the host could be established within the adapter's connect timeout. */
public class AssetUnreachableException extends RuntimeException {

    public AssetUnreachableException(String message, Throwable cause) {
        super(message, cause);
    }
}
