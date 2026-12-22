package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Failure of a single frame. Carries the protocol error code rather than a free-form reason so
 * peers can branch on it across versions.
 */
public record ErrorFrame(ErrorCode code, String message, String relatedCommandId) {
    public ErrorFrame {
        Objects.requireNonNull(code, "code");
    }
}
