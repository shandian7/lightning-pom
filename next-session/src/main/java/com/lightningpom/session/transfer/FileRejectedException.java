package com.lightningpom.session.transfer;

/**
 * A file request that will not be served, with the rule that says why.
 *
 * <p>A distinct type rather than {@code IllegalArgumentException} or {@code IOException} because every
 * caller here is answering a peer over the wire: the rejection is an expected outcome that has to travel
 * back as a named reason, not a stack trace, and it must not be confused with the disk actually failing.
 */
public class FileRejectedException extends RuntimeException {

    public FileRejectedException(String reason) {
        super(reason);
    }
}
