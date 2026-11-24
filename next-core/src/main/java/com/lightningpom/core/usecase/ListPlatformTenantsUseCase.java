package com.lightningpom.core.usecase;

import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import java.util.List;
import java.util.UUID;

/** Platform metadata: the tenant registry, never a tenant's business rows. */
public final class ListPlatformTenantsUseCase {

    private final TenantStore tenants;
    private final PlatformAdminStore admins;

    public ListPlatformTenantsUseCase(TenantStore tenants, PlatformAdminStore admins) {
        this.tenants = tenants;
        this.admins = admins;
    }

    public List<TenantRecord> list(Principal caller) {
        requirePlatformAdmin(caller, admins);
        return tenants.listAll();
    }

    static void requirePlatformAdmin(Principal caller, PlatformAdminStore admins) {
        if (!admins.exists(UUID.fromString(caller.id()))) {
            throw new AuthorizationException("principal " + caller.id() + " is not a platform administrator");
        }
    }
}
