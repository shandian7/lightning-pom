package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The sender says it has sent everything, and hands over what the receiver must independently agree to.
 *
 * <p>{@code totalBytes} and {@code sha256} repeat the {@link FileOpen} declaration: a transfer that arrived
 * short or with a hole would otherwise publish a file that matches a digest nobody checked it against.
 */
public record FileClose(String transferId, long totalBytes, OpaqueBytes sha256) implements TransferFrame {

    public FileClose {
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(sha256, "sha256");
        if (totalBytes <= 0) {
            throw new IllegalArgumentException("totalBytes must be positive");
        }
        if (sha256.length() != 32) {
            throw new IllegalArgumentException("the file digest must be a SHA-256, got " + sha256.length() + " bytes");
        }
    }
}
