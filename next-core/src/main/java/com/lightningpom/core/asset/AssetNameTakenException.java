package com.lightningpom.core.asset;

/** A tenant already has an asset under that name; names are the operator's handle, not a comment. */
public class AssetNameTakenException extends RuntimeException {

    public AssetNameTakenException(String message) {
        super(message);
    }
}
