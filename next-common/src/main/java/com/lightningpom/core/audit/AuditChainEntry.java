package com.lightningpom.core.audit;

/**
 * An {@link AuditEvent} as stored, with its position in its service's chain.
 *
 * <p>The service is part of the entry rather than a property of the reader: a tenant trajectory is
 * made by laying several services' chains side by side, so each row has to say which chain it came
 * from. That is also what lets {@link AuditChain} pick the legacy hash for a pre-split row and the
 * service-aware hash for a new one.
 */
public record AuditChainEntry(long seq, String service, AuditEvent event, String hash, String prevHash) {

    /**
     * Backward-compatible form for a pre-split row. The four-argument shape predates the service
     * dimension; keeping it means every existing chain test still builds an entry that verifies with
     * the legacy hash.
     */
    public AuditChainEntry(long seq, AuditEvent event, String hash, String prevHash) {
        this(seq, AuditChain.LEGACY_SERVICE, event, hash, prevHash);
    }
}
