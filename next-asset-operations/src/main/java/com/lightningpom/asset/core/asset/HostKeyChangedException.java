package com.lightningpom.asset.core.asset;

/**
 * The host presented a key different from the one pinned for this asset. This is refused before any
 * credential is offered; the answer names both fingerprints so an operator can compare them out of
 * band, and the only way past it is an explicit fingerprint reset.
 */
public class HostKeyChangedException extends RuntimeException {

    private final String pinned;
    private final String presented;

    public HostKeyChangedException(String pinned, String presented) {
        super("host key changed: pinned " + pinned + ", presented " + presented);
        this.pinned = pinned;
        this.presented = presented;
    }

    public String pinned() {
        return pinned;
    }

    public String presented() {
        return presented;
    }
}
