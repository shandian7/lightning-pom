package com.lightningpom.asset.core.terminal;

/** The asset exists but has never had its host key pinned, so a terminal would have to trust a stranger. */
public class HostKeyUnpinnedException extends RuntimeException {

    public HostKeyUnpinnedException(String message) {
        super(message);
    }
}
