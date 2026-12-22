package com.lightningpom.core.system;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One platform backup record. It names a file the process created, never the key that opens it. */
public record SystemBackup(
        UUID id,
        int formatVersion,
        Instant createdAt,
        long sizeBytes,
        String sha256,
        String storagePath,
        String remoteKey,
        Status status,
        String createdBy,
        String note) {

    public enum Status {
        READY,
        RESTORE_STAGED,
        FAILED
    }

    public SystemBackup {
        if (id == null || createdAt == null || createdBy == null || storagePath == null) {
            throw new IllegalArgumentException("a backup needs an id, a time, a path and a creator");
        }
        if (formatVersion < 1 || sizeBytes < 0) {
            throw new IllegalArgumentException("a backup needs a positive format and a non-negative size");
        }
        if (sha256 == null || sha256.length() != 64) {
            throw new IllegalArgumentException("a backup needs a SHA-256");
        }
        if (remoteKey != null && remoteKey.length() > 512) {
            throw new IllegalArgumentException("a remote key is at most 512 characters");
        }
        status = Objects.requireNonNull(status, "status");
    }
}
