package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Asks one machine to delete one file.
 *
 * <p>The frame exists because the file channel had no way to take a file back off a machine. A release can
 * put a file there and a rollback has to be able to take it away again: a file the platform itself created
 * during a release has to be removable by the platform, without an operator logging in and running a
 * command by hand.
 *
 * <p>{@code relativePath} is relative to {@code rootId}, exactly as it is on every other file frame, and
 * the agent resolves it against the roots it configured - never against a path the peer supplied whole.
 * The frame names one file; a directory is not a file, and deleting a tree is not something a release
 * rollback needs.
 *
 * <p>It carries a transfer id so the answer can be routed like any other file frame: the session's reply
 * queue is keyed by that id, and a machine that answers after the caller gave up is dropped rather than
 * queued for nobody.
 */
public record FileDeleteRequest(String transferId, String rootId, String relativePath) implements TransferFrame {

    public FileDeleteRequest {
        Objects.requireNonNull(transferId, "transferId");
        if (transferId.isBlank()) {
            throw new IllegalArgumentException("transferId must not be blank");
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
    }
}
