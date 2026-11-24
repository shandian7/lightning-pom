package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Stops one build the control plane no longer waits for. The runner kills the clone or the command and
 * still answers with {@link BuildEnd} carrying {@code CANCELLED}: a stopped build is an outcome, not a
 * protocol failure, exactly as a cancelled exec still ends with its exit frame.
 *
 * <p>A cancel naming a build that already ended is not an error; the end frame is already on its way.
 */
public record BuildCancel(String requestId) {

    public BuildCancel {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
    }
}
