package com.lightningpom.core.audit;

import com.lightningpom.core.security.Digests;
import java.util.List;
import java.util.OptionalLong;

/**
 * SHA-256 chain over the audit trail: every row's hash covers its own fields and the previous
 * row's hash, so rewriting or deleting one event breaks everything after it.
 */
public final class AuditChain {

    public static final String GENESIS = "0000000000000000000000000000000000000000000000000000000000000000";

    private AuditChain() {}

    public static String hashOf(long seq, AuditEvent event, String prevHash) {
        return Digests.sha256Hex(seq + "|" + event.id() + "|" + event.tenant() + "|" + event.actor() + "|"
                + event.action() + "|" + event.target() + "|" + event.detail() + "|"
                + event.occurredAt().getEpochSecond() + "|" + prevHash);
    }

    /**
     * Returns the sequence number of the first entry that no longer matches its own hash or its
     * predecessor, or empty when the whole chain is intact.
     */
    public static OptionalLong firstViolation(List<AuditChainEntry> chain) {
        return firstViolationAfter(chain, GENESIS);
    }

    /**
     * Same check for a page that continues an earlier one: the first entry of page two is only valid
     * against the last hash of page one, so verifying a long chain a page at a time needs the
     * predecessor handed in.
     */
    public static OptionalLong firstViolationAfter(List<AuditChainEntry> chain, String previousHash) {
        String previous = previousHash;
        for (AuditChainEntry entry : chain) {
            if (!entry.prevHash().equals(previous)
                    || !entry.hash().equals(hashOf(entry.seq(), entry.event(), previous))) {
                return OptionalLong.of(entry.seq());
            }
            previous = entry.hash();
        }
        return OptionalLong.empty();
    }
}
