package com.lightningpom.session;

/**
 * A frame that failed to parse. Raised instead of returning a half-populated frame, so a caller
 * cannot accidentally act on a message whose type it misread.
 */
public class InvalidFrameException extends RuntimeException {

    public InvalidFrameException(String message) {
        super(message);
    }

    public InvalidFrameException(String message, Throwable cause) {
        super(message, cause);
    }
}
