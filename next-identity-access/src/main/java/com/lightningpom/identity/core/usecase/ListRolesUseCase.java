package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RoleDefinition;
import com.lightningpom.core.security.RoleStore;
import java.util.List;

/** Lists the caller tenant's role definitions; reading the roster needs READ_MEMBERSHIP. */
public final class ListRolesUseCase {

    private final RoleStore roles;

    public ListRolesUseCase(RoleStore roles) {
        this.roles = roles;
    }

    public List<RoleDefinition> list(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.READ_MEMBERSHIP, caller.tenant());
        return roles.list(caller.tenant());
    }
}
