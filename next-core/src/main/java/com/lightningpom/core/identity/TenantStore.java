package com.lightningpom.core.identity;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The registry of tenants themselves, as distinct from who belongs to them ({@link UserStore}).
 *
 * <p>Split in two because the questions differ: membership is asked per person and per role, and a tenant is
 * asked about by id and has one name. Putting them in one port would mean a method that reads a tenant exists
 * next to four that write roles, and the arch rules cannot tell that apart.
 */
public interface TenantStore {

    /**
     * Registers a tenant. Fails when the id is already taken — a tenant is never re-created over an old one,
     * because its audit chain and its agents would still be pointing at the history that was there.
     */
    void create(TenantId tenant, String displayName, Instant at);

    Optional<String> displayNameOf(TenantId tenant);

    /** Platform metadata read; the default keeps the small test doubles compiling. */
    default List<TenantRecord> listAll() {
        return List.of();
    }

    /** A tenant with no row (the standalone bootstrap) is active by definition. */
    default TenantStatus statusOf(TenantId tenant) {
        return TenantStatus.ACTIVE;
    }

    /** Supervisory reads fail open on a transient store error; the caller decides how to report it. */
    default boolean isSuspendedSafely(TenantId tenant, Consumer<RuntimeException> onFailure) {
        try {
            return statusOf(tenant) == TenantStatus.SUSPENDED;
        } catch (TenantStatusUnavailableException unavailable) {
            onFailure.accept(unavailable);
            return false;
        }
    }

    default void setStatus(TenantId tenant, TenantStatus status) {
        throw new UnsupportedOperationException("this tenant store cannot change tenant status");
    }
}
