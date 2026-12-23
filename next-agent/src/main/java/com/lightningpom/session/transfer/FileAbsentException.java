package com.lightningpom.session.transfer;

/**
 * The file a peer named is not there.
 *
 * <p>A distinct type rather than a reason sentence on {@link FileRejectedException}, because the answer
 * the agent sends back is a code and the caller branches on it: "there was nothing to read" and "the path
 * is not one this agent will read" are different answers, and a release's rollback capture has to tell
 * them apart without parsing text. The message still carries the rule, for the operator reading a log.
 */
public final class FileAbsentException extends FileRejectedException {

    public FileAbsentException(String reason) {
        super(reason);
    }
}
