package com.lightningpom.core.security;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The platform administrator list; deliberately separate from tenant roles. */
public interface PlatformAdminStore {

    boolean exists(UUID userId);

    List<UUID> list();

    int count();

    void grant(UUID userId, String actor, Instant now);

    void revoke(UUID userId);
}
