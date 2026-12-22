package com.lightningpom.core.security;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The platform administrator list; deliberately separate from tenant roles. */
public interface PlatformAdminStore {

    boolean exists(UUID userId);

    List<UUID> list();

    void grant(UUID userId, String actor, Instant now);

    /** Atomically refuses to remove the last administrator. */
    void revokeUnlessLast(UUID userId);

    /** The platform-admin flag is part of the permission snapshot; changing it bumps the pair's version. */
    default void bumpPermissionVersion(UUID userId) {
        // no storage for the version here
    }
}
