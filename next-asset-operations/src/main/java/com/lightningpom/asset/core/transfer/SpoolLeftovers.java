package com.lightningpom.asset.core.transfer;

import java.util.List;
import java.util.Objects;

/**
 * What one instance's transfer spool can say about transfers whose driver is gone (T162).
 *
 * <p>Two shapes, both read off the disk instead of off a heartbeat: a download that was published into
 * {@code pulls/} (the whole file arrived and its digest verified, but nobody wrote the terminal), and a
 * half-received transfer whose own deadline has passed. The first is the pull analogue of the push
 * delivered-orphan; the second is the shape the ledger would otherwise keep calling "in flight" until age
 * forgets it.
 */
public record SpoolLeftovers(List<Delivered> delivered, List<String> abandoned) {

    public SpoolLeftovers {
        delivered = List.copyOf(delivered);
        abandoned = List.copyOf(abandoned);
    }

    /**
     * A published download: the receiver measured it and verified the digest before renaming it into place,
     * which is the same claim a normal close makes.
     */
    public record Delivered(String transferId, long sizeBytes, String sha256) {

        public Delivered {
            Objects.requireNonNull(transferId, "transferId");
            Objects.requireNonNull(sha256, "sha256");
            if (sizeBytes < 0) {
                throw new IllegalArgumentException("a delivered size cannot be negative, got " + sizeBytes);
            }
        }
    }
}
