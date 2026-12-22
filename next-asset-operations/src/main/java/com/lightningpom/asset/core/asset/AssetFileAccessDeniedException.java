package com.lightningpom.asset.core.asset;

/**
 * The remote account was refused by the host's own filesystem permissions. This is not a platform role
 * refusal: the caller was allowed to ask, and the SSH account could not read the file. Keeping the two apart
 * matters because one is fixed by an operator's role and the other by the server's own permission bits.
 */
public class AssetFileAccessDeniedException extends RuntimeException {

    public AssetFileAccessDeniedException(String message) {
        super(message);
    }
}
