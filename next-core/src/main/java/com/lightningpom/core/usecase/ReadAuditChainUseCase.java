package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * Hands the audit trail to a caller and says whether it still verifies.
 *
 * <p>The rehashing happens here rather than trusting the stored hashes: the point of the chain is that
 * whoever reads it recomputes it, so a database edit that also rewrote a {@code hash} column would be
 * caught by the mismatch with its predecessor.
 *
 * <p>A partial read reports what it could not see. {@code afterSeq} is a cursor, so a caller paging
 * through a long trail gets a verdict on the pages it read and must not read {@code intact} as a claim
 * about the whole chain.
 */
public final class ReadAuditChainUseCase {

    static final int MAX_PAGE = 500;

    private final AuditRecorder audit;

    public ReadAuditChainUseCase(AuditRecorder audit) {
        this.audit = audit;
    }

    public AuditReading read(Principal caller, TenantId tenant, long afterSeq, int limit) {
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_AUDIT, ResourceType.AUDIT_EVENT, tenant);

        if (limit <= 0 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE);
        }

        AuditChainWalker.ForwardPage page = AuditChainWalker.ForwardPage.after(audit, tenant, afterSeq, limit);
        OptionalLong violation = AuditChain.firstViolation(page.entries());
        Long brokenAtSeq = violation.isPresent() ? violation.getAsLong() : null;

        return new AuditReading(
                page.entries().stream()
                        .filter(entry -> inScope(scope, entry, caller))
                        .toList(),
                brokenAtSeq,
                page.possiblyMore());
    }

    public record AuditReading(List<AuditChainEntry> entries, Long brokenAtSeq, boolean possiblyMore) {

        public boolean intact() {
            return brokenAtSeq == null;
        }
    }

    /**
     * The last {@code limit} events before {@code beforeSeq}, newest first — the page an operator actually
     * wants, in one read instead of one read per page skipped.
     *
     * <p><b>The page fetches one row more than it returns, and that row does two jobs.</b> A chain link is
     * only verifiable against its predecessor, so a back-to-front page has no anchor at its bottom end and
     * would have to either claim {@code intact} about links it never checked or refuse to verify anything.
     * The extra older row is the predecessor: it is dropped from the result and used as the starting hash.
     * The same row is also the exact answer to "is there anything older" — unlike {@code possiblyMore} above,
     * which infers that from a page that merely looks full.
     *
     * <p><b>When there is no extra row, the page claims to reach the beginning of the chain, and that claim is
     * checked rather than assumed.</b> Anchoring at the genesis means an event whose {@code prevHash} is not
     * the genesis — a chain with rows missing below it — is reported broken at its own sequence number. Deleting
     * from this table is not possible through any port, so a hole here is either a hand in the database or a
     * bug in this class, and both are worth a red assertion rather than a quiet {@code intact}.
     *
     * <p>The verification itself runs front-to-back on the reversed page: {@code AuditChain} walks a chain in
     * the direction its hashes were made, and the order the caller gets back is a presentation decision, not
     * an input to the check.
     */
    public AuditTail tail(Principal caller, TenantId tenant, long beforeSeq, int limit) {
        ResolvedScope scope =
                RoleBasedAuthorizer.requireRows(caller, Action.READ_AUDIT, ResourceType.AUDIT_EVENT, tenant);

        if (limit <= 0 || limit > MAX_PAGE) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE);
        }

        AuditChainWalker.BackwardPage page = AuditChainWalker.BackwardPage.before(audit, tenant, beforeSeq, limit);

        List<AuditChainEntry> ascending = new ArrayList<>(page.entries()).reversed();
        OptionalLong violation = AuditChain.firstViolationAfter(ascending, page.anchor());
        Long brokenAtSeq = violation.isPresent() ? violation.getAsLong() : null;

        return new AuditTail(
                page.entries().stream()
                        .filter(entry -> inScope(scope, entry, caller))
                        .toList(),
                brokenAtSeq,
                page.hasOlder());
    }

    private static boolean inScope(ResolvedScope scope, AuditChainEntry entry, Principal caller) {
        return scope.allows(entry.event().id(), null, caller.id());
    }

    /**
     * {@code entries} is newest first — the order the caller asked for by asking for the tail.
     */
    public record AuditTail(List<AuditChainEntry> entries, Long brokenAtSeq, boolean hasOlder) {

        public boolean intact() {
            return brokenAtSeq == null;
        }
    }
}
