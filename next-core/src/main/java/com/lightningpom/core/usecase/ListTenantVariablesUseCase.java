package com.lightningpom.core.usecase;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.core.variable.TenantVariableStore;

/**
 * The tenant's variable set, as the console may see it (M15-5).
 *
 * <p>One page of names, never a value: a secret's plaintext has no read path at all, and a plaintext row is
 * still withheld because the page exists to manage names rather than to display configuration. Granting this to
 * OWNER is the design's call - the list is the keyring's inventory, and the same role already decides what the
 * tenant's automation may reach.
 */
public final class ListTenantVariablesUseCase {

    private final TenantVariableStore store;

    public ListTenantVariablesUseCase(TenantVariableStore store) {
        this.store = store;
    }

    public PageResult<TenantVariable> page(Principal caller, PageRequest request) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_TENANT_VARIABLES, caller.tenant());
        return store.page(caller.tenant(), request);
    }
}
