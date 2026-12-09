package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.OptionalLong;

/**
 * Walks a tenant's whole audit chain and reports the first entry that no longer verifies.
 *
 * <p>{@link ReadAuditChainUseCase} checks the page it hands over; that is not the same as knowing the
 * trail is intact. Nobody reads a million rows one page at a time, so without this the answer to "has
 * anything been rewritten?" would be "only for the part someone happened to look at".
 *
 * <p>The walk is capped, and the result says so rather than quietly claiming completeness: an operator
 * who wants the whole of an enormous trail raises the cap or runs the check in a job. Hashing 50 000
 * entries is tens of milliseconds, so this is a request, not a batch job.
 */
public final class VerifyAuditChainUseCase {

    private final AuditRecorder audit;
    private final int pageSize;
    private final long maxEvents;

    public VerifyAuditChainUseCase(AuditRecorder audit, int pageSize, long maxEvents) {
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be positive");
        }
        this.audit = audit;
        this.pageSize = pageSize;
        this.maxEvents = maxEvents;
    }

    public AuditHealth verify(Principal caller, TenantId tenant) {
        // READ_AUDIT is declared row-scoped in the action catalog. Verifying a chain is stricter than reading
        // a page of it: the hashes link every row, so a caller restricted to SELF or to a few row ids would be
        // asked to believe a "chain intact" verdict about rows they cannot see. Require the tenant-wide
        // reading the whole walk actually needs, rather than the action-level grant the catalog alone gives.
        var scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_AUDIT, ResourceType.AUDIT_EVENT, tenant);
        if (!scope.tenantWide()) {
            throw new AuthorizationException("verifying the audit chain needs tenant-wide READ_AUDIT");
        }

        String[] previous = {AuditChain.GENESIS};
        Long[] brokenAtSeq = {null};
        AuditChainWalker.Walk walk = AuditChainWalker.forward(audit, tenant, pageSize, maxEvents, page -> {
            OptionalLong violation = AuditChain.firstViolationAfter(page, previous[0]);
            if (brokenAtSeq[0] == null && violation.isPresent()) {
                brokenAtSeq[0] = violation.getAsLong();
            }
            previous[0] = page.getLast().hash();
            return false;
        });

        return new AuditHealth(walk.eventsRead(), brokenAtSeq[0], walk.complete());
    }

    public record AuditHealth(long events, Long brokenAtSeq, boolean complete) {

        public boolean intact() {
            return brokenAtSeq == null;
        }
    }
}
