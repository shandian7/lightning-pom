package com.lightningpom.asset.core.asset;

/**
 * The write was refused because the remote state is not what the caller based it on: a text body changed under
 * an editor's digest, an upload would overwrite without being asked to, a new name or directory already exists.
 *
 * <p>It is deliberately not a subclass of the not-found or permission refusals: 409 tells the operator to read
 * again or choose another name, which is a different next step from "the file is gone" or "the account may not
 * write here".
 */
public class AssetFileConflictException extends RuntimeException {

    public AssetFileConflictException(String message) {
        super(message);
    }
}
