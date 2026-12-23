package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The hook rows. A configuration has at most one, and the row is replaced rather than versioned. */
public interface BuildHookStore {

    Optional<BuildHook> find(TenantId tenant, UUID configId);

    /** Inserts or replaces the row for its configuration. */
    void save(BuildHook hook);

    boolean delete(TenantId tenant, UUID configId);

    /**
     * Claims one delivery so it can start at most one build.
     *
     * <p>A signature proves the delivery came from someone holding the secret. It does not prove it was
     * presented once: the timestamp is signed and the window is bounded, but inside that window the same
     * signed pair can be replayed, and each replay would start another build. The claim is the primary key
     * on (tenant, config, idempotency key) - the second presentation loses the insert.
     *
     * @param idempotencyKey derived from the delivery itself, so the same delivery always yields the same key
     * @param timestampSeconds the signed timestamp, kept for the record and for pruning
     * @param bodySha256 the digest of the body the signature covered
     * @param now the instant the claim is recorded at
     * @return true when this caller claimed the delivery, false when it was already consumed
     */
    boolean reserveRequest(
            TenantId tenant,
            UUID configId,
            String idempotencyKey,
            long timestampSeconds,
            String bodySha256,
            Instant now);

    /**
     * Gives a claim back. Used when the delivery was accepted but the build could not be started, so the
     * sender's retry is treated as the first attempt rather than as a replay.
     */
    void releaseRequest(TenantId tenant, UUID configId, String idempotencyKey);

    /**
     * Drops claims older than {@code before}. Past the signature window the same delivery fails the
     * timestamp check anyway, so a row that outlived it defends nothing.
     *
     * @return how many rows were removed
     */
    int cleanupRequests(Instant before);
}
