package com.lightningpom.protocol;

import java.time.Instant;
import java.util.Objects;

/**
 * The control plane asking an agent for one of its files.
 *
 * <p>Deliberately not {@link FileOpen}. A push is declared by the party that holds the bytes, and in a pull
 * that is the agent: asking the requester to state the size and digest it cannot know would mean either
 * reading the file twice — once to hash it, once to send it — or sending zeros and hoping. So this frame
 * carries intent, and the answer carries the facts.
 */
public record FilePullRequest(String transferId, String rootId, String relativePath, int chunkBytes, Instant expiresAt)
        implements TransferFrame {

    public FilePullRequest {
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (transferId == null || !transferId.matches("[0-9a-fA-F-]{1,64}")) {
            throw new IllegalArgumentException("transferId must be hex digits and dashes, not '" + transferId + "'");
        }
        if (rootId == null || rootId.isBlank()) {
            throw new IllegalArgumentException("rootId is required");
        }
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("relativePath is required");
        }
        if (relativePath.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("relativePath must not contain NUL");
        }
        if (chunkBytes <= 0 || chunkBytes > FileOpen.MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("chunkBytes must be between 1 and " + FileOpen.MAX_CHUNK_BYTES);
        }
    }
}
