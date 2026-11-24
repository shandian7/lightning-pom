package com.lightningpom.core.security;

import com.lightningpom.core.TenantId;

/** Loads one caller's effective permissions from the role tables. */
public interface PermissionResolver {

    PermissionSnapshot resolve(TenantId tenant, String userId);

    /** True once this member has gone through role assignment/revocation; an empty role set then means deny. */
    boolean isManaged(TenantId tenant, String userId);
}
