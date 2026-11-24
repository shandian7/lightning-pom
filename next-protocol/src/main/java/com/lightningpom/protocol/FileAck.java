package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Receipt for everything received up to and including {@code throughIndex}.
 *
 * <p>One cumulative number rather than per-block acks, because the sender's window is what has to stay
 * inside the control plane's send buffer: an ack moves the window, and a lost ack only delays it — the
 * receiver is idempotent by block index, so a retransmit is never wrong.
 */
public record FileAck(String transferId, int throughIndex, long bytesReceived) implements TransferFrame {

    public FileAck {
        Objects.requireNonNull(transferId, "transferId");
        if (throughIndex < 0) {
            throw new IllegalArgumentException("throughIndex must not be negative");
        }
        if (bytesReceived < 0) {
            throw new IllegalArgumentException("bytesReceived must not be negative");
        }
    }
}
