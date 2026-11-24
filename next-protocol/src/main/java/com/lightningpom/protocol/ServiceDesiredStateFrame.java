package com.lightningpom.protocol;

import java.util.Objects;

/** Frame 72: start, stop or restart one service. */
public record ServiceDesiredStateFrame(String requestId, String serviceId, ServiceAction action) {

    public ServiceDesiredStateFrame {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
        if (action == null) {
            throw new IllegalArgumentException("action is required");
        }
    }
}
