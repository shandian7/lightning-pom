package com.lightningpom.core.audit;

/**
 * An {@link AuditEvent} as stored, with its position in the per-tenant chain.
 */
public record AuditChainEntry(long seq, AuditEvent event, String hash, String prevHash) {}
