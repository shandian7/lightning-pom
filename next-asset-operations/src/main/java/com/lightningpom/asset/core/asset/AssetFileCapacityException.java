package com.lightningpom.asset.core.asset;

/**
 * The file manager's staging area or its archive slots are already committed to somebody else's request.
 *
 * <p>Extraction and compression both hold a copy of the bytes on the control plane before anything reaches the
 * host. One account with {@code MANAGE_FILES} could otherwise open enough of them to fill the temporary disk or
 * the request pool, which is a denial of service against every tenant on the instance. The refusal is temporary
 * by construction - the operator retries when the other request finishes - so it is a 503, not a 400.
 */
public class AssetFileCapacityException extends RuntimeException {

    public AssetFileCapacityException(String message) {
        super(message);
    }
}
