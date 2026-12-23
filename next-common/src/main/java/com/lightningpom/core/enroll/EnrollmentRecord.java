package com.lightningpom.core.enroll;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;

/**
 * A published enrollment code. Only the SHA-256 digest of the secret is ever stored, and
 * {@code agentName} is fixed up front so a stolen code cannot be used to enroll a machine under an
 * attacker-chosen name.
 */
public record EnrollmentRecord(
        String digest, TenantId tenant, String agentName, String createdBy, Instant expiresAt, Instant redeemedAt) {

    public EnrollmentRecord {
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agentName, "agentName");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    public boolean isRedeemed() {
        return redeemedAt != null;
    }
}
