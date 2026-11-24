package com.lightningpom.core.system;

/** The release source could not be read - a different answer from "there is no newer release". */
public class ReleaseChannelException extends RuntimeException {

    public ReleaseChannelException(String message) {
        super(message);
    }

    public ReleaseChannelException(String message, Throwable cause) {
        super(message, cause);
    }
}
