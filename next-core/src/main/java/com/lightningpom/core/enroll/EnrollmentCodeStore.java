package com.lightningpom.core.enroll;

import java.time.Instant;
import java.util.Optional;

/**
 * The one-time codes that let a machine join a tenant.
 *
 * <p>Lookup is by digest alone, and that is a decision rather than an oversight. A bare machine arrives
 * knowing nothing but its code — it cannot say which tenant it belongs to, and asking it to would mean
 * trusting a caller-supplied tenant id before anybody has been authenticated. The code carries the answer:
 * the tenant is whatever the record says it is. This makes {@code enrollment_code} the fourth table read
 * before a tenant is determined, next to {@code app_user}, {@code agent.public_key} and {@code login_failure},
 * for the same reason as those three: the determination itself is what the row is being consulted about.
 * What the digest-only lookup does not weaken is the property the tenant-scoped version was written for —
 * a code minted for tenant A still cannot enroll a machine in tenant B, because the record it resolves to
 * names A. The caller never got to choose.
 */
public interface EnrollmentCodeStore {

    void save(EnrollmentRecord record);

    /**
     * Empty when no code has that digest. Two tenants minting the same digest is refused at insert, which
     * is why this lookup has exactly one answer.
     */
    Optional<EnrollmentRecord> find(String digest);

    /**
     * Atomically consumes an unredeemed, unexpired code. Returns the record only for the caller that actually
     * won the redemption; a second caller with the same digest gets empty.
     *
     * <p>The expiry check belongs in the same statement as the claim: comparing an expiry read a moment
     * earlier is a window in which a code can expire and still be redeemed.
     */
    Optional<EnrollmentRecord> redeem(String digest, Instant now);
}
