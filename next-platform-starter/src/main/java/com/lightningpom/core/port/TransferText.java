package com.lightningpom.core.port;

/**
 * The text a file transfer is described by, checked once for both directions.
 *
 * <p>Blank is refused because a transfer that cannot say which root or which path gives the agent nothing to
 * act on. Control characters are refused for two plainer reasons than safety: the agent's own admission point
 * ({@code FileRoots}) rejects them, so sending them costs a whole handshake to be told no, and a string that
 * survives the round trip ends up inside the audit detail, which is read as {@code key=value} pairs by
 * whoever follows the trail later.
 *
 * <p>This is not a second copy of the agent's rule. The agent decides what may touch its disk and keeps that
 * decision for itself; this is the control plane refusing its own callers before bothering a customer machine
 * with it.
 */
final class TransferText {

    private TransferText() {}

    static void require(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                throw new IllegalArgumentException(field + " may not contain control characters");
            }
        }
    }
}
