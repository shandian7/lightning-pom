package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.MenuCatalog;
import com.lightningpom.core.security.MenuItem;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;

/** The stable page/button catalog an operator binds to roles. */
public final class ListMenusUseCase {

    public List<MenuItem> list(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.READ_MEMBERSHIP, caller.tenant());
        return MenuCatalog.all();
    }
}
