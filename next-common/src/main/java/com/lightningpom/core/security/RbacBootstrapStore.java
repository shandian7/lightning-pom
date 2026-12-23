package com.lightningpom.core.security;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;

/** Persistence half of RoleBootstrap: enumerate tenants and initialize one idempotently. */
public interface RbacBootstrapStore {

    List<TenantId> tenantIds();

    /** Creates the missing built-in roles, actions, menus, scopes and member links for one tenant. */
    void initializeTenant(TenantId tenant, List<RoleSeed> roles, Instant now);
}
