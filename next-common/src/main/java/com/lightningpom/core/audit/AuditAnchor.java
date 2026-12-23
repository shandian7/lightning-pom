package com.lightningpom.core.audit;

import com.lightningpom.core.TenantId;
import java.time.Instant;

/**
 * One witness that a tenant's chain had a given head at a given moment.
 *
 * <p>The chain proves its own rows are in the right order and unmodified; it cannot prove that none of them
 * were removed, or that the whole tail was rewritten consistently. Both of those are things a database
 * administrator can do with the database alone. An anchor is the same fact stated outside the database: this
 * tenant's row {@code seq} hashed to {@code hash} at {@code publishedAt}.
 *
 * <p>Anchors are appended, never edited. The value is only worth something if a later anchor can be compared
 * with an earlier one and a contradiction is treated as an incident rather than repaired - which is why the sink
 * refuses to overwrite and the keeper refuses to publish a head that is behind the last anchor it published.
 */
public record AuditAnchor(TenantId tenant, long seq, String hash, Instant publishedAt) {

    public AuditAnchor {
        if (tenant == null) {
            throw new IllegalArgumentException("an anchor names the tenant whose chain it witnesses");
        }
        if (seq < 0) {
            throw new IllegalArgumentException("a chain sequence cannot be negative: " + seq);
        }
        if (hash == null || hash.isBlank()) {
            throw new IllegalArgumentException("an anchor without a hash witnesses nothing");
        }
        if (publishedAt == null) {
            throw new IllegalArgumentException("an anchor has to say when it was taken");
        }
    }
}
