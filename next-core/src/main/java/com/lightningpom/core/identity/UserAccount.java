package com.lightningpom.core.identity;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A human identity, global rather than tenant scoped. {@code passwordHash} is null for a person who
 * only ever signs in through an external issuer.
 *
 * <p>{@code passwordChangeRequired} says the current secret is one somebody else chose, so the person it was
 * chosen for has not finished with it. It is a fact about the credential rather than about a tenant, which is
 * why it sits here and not on a membership row: whoever rotates it lifts it for every tenant at once, because
 * there is only one secret to rotate.
 */
public record UserAccount(
        UUID id,
        String loginName,
        String displayName,
        String passwordHash,
        Origin origin,
        Status status,
        boolean passwordChangeRequired,
        Instant createdAt) {

    public enum Origin {
        LOCAL,
        OIDC
    }

    public enum Status {
        ACTIVE,
        DISABLED
    }

    public UserAccount {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(loginName, "loginName");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    public boolean hasLocalSecret() {
        return passwordHash != null && !passwordHash.isBlank();
    }

    /**
     * An account whose secret was chosen by the person who will use it: the bootstrap operator, on a fresh
     * install, is that case, and nothing here would be true if they were told to rotate a password they had
     * just typed themselves.
     */
    public static UserAccount local(UUID id, String loginName, String displayName, String passwordHash, Instant at) {
        return new UserAccount(id, loginName, displayName, passwordHash, Origin.LOCAL, Status.ACTIVE, false, at);
    }

    /**
     * An account created by somebody else's hand — the only way a new local account arrives on a running
     * system — so its first act is to replace the secret it was given.
     */
    public static UserAccount localAwaitingRotation(
            UUID id, String loginName, String displayName, String passwordHash, Instant at) {
        return new UserAccount(id, loginName, displayName, passwordHash, Origin.LOCAL, Status.ACTIVE, true, at);
    }
}
