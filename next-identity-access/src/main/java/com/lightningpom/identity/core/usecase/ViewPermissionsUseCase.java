package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;

/** Reads the caller's own effective permissions; there is no tenant resource to authorize separately. */
public final class ViewPermissionsUseCase {

    private final PermissionResolver resolver;

    public ViewPermissionsUseCase(PermissionResolver resolver) {
        this.resolver = resolver;
    }

    public PermissionSnapshot view(Principal caller) {
        return resolver.resolve(caller.tenant(), caller.userId().toString());
    }
}
