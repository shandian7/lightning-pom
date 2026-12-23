package com.lightningpom.core.identity;

import java.util.Optional;
import java.util.UUID;

/**
 * The one read a request makes before it decides anything about the signed-in account.
 *
 * <p>It replaces three per-request reads — {@code operator_session} liveness, the account's rotation flag and the
 * second-factor registration — with one statement, and it exists as a port rather than as a method on
 * {@link UserStore} or the session registry because it answers a question about them together: does this digest
 * still name a live session of this account, and if so what do that account's two gates want.
 *
 * <p><b>No cross-request caching.</b> A caller must not hold the answer beyond the request that produced it: an
 * eviction, a role change, a password reset or an enrollment is supposed to take effect at the next request, and
 * a cache would be a second, older answer to the same question. The request decides where the value lives (see
 * {@code OperatorSessionFilter}'s request attribute); this port only produces it.
 */
public interface SessionAccountStateStore {

    /**
     * The state of the one session that both names this digest and belongs to this account.
     *
     * <p>The account id is part of the predicate, not decoration: a digest is the capability, so a row found by
     * it alone could be returned for a caller who did not own it if the session and the principal ever
     * disagreed. Binding both in the same statement means "empty" answers "no such live session of this caller"
     * with no second read to disagree.
     */
    Optional<SessionAccountState> findForSession(String sessionDigest, UUID userId);
}
