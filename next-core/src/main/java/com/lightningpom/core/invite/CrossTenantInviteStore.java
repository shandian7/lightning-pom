package com.lightningpom.core.invite;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Storage for cross-tenant invite codes. Reads are driven by the token hash alone - there is deliberately
 * no lookup by resource, recipient or counterparty, so the table cannot become a cross-tenant query door.
 */
public interface CrossTenantInviteStore {

    /** Inserts one invite; the caller's unit of work makes the write and its audit atomic. */
    void create(CrossTenantInvite invite);

    /** The single row holding this token hash; redemption stays atomic through {@link #redeem}. */
    Optional<CrossTenantInvite> findByTokenHash(String hash);

    /**
     * Atomically consumes one use. The whole condition lives in the {@code WHERE} clause - unrevoked,
     * unexpired, below {@code max_uses} - so two redemptions of one code cannot both win; the caller
     * judges success by the affected row count (0 = somebody else claimed it first).
     */
    int redeem(UUID id, UUID redeemerTenantId, String redeemerUserId, Instant now);

    /** Revokes one invite, but only when the named tenant issued it. 0 rows means not ours / already revoked. */
    int revoke(UUID id, UUID tenantId, Instant now);

    /** An issuer's own invites, newest first; the revoke list the console renders. */
    List<CrossTenantInvite> listByIssuer(UUID tenantId, int limit, long offset);

    int countByIssuer(UUID tenantId);
}
