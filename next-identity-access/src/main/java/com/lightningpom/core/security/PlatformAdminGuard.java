package com.lightningpom.core.security;

import java.util.Objects;
import java.util.UUID;

/**
 * The boundary between a tenant's membership powers and the installation's platform administrators.
 *
 * <p>The two grant systems are separate on purpose: a tenant OWNER can reach every member of that tenant,
 * and a platform administrator is often one of those members. Without this guard the tenant's owner could
 * reset the credential, clear the second factor or suspend the one account that administers the whole
 * installation - a reach no role in the tenant model ever granted. The rule is symmetric to
 * {@link RoleBasedAuthorizer}'s platform checks: a tenant-level write may not name a platform administrator
 * unless the caller is one too.
 */
public final class PlatformAdminGuard {

    private PlatformAdminGuard() {}

    /**
     * Refuses a tenant-level identity write aimed at a platform administrator by somebody who is not one.
     *
     * <p>Callers run this only after the target has been proved to be a member of the caller's tenant: an id
     * that is not a member keeps answering with the port's one "not in this tenant" sentence, so this check
     * cannot become a second oracle for which accounts are platform administrators.
     */
    public static void requireTenantReach(UUID target, Principal caller, PlatformAdminStore admins) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(admins, "admins");
        if (admins.exists(target) && !admins.exists(caller.userId())) {
            throw new AuthorizationException("a platform administrator's account is managed from the platform surface");
        }
    }
}
