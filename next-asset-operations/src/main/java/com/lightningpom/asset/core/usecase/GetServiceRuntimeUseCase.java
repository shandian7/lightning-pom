package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import java.util.UUID;

/**
 * Reads the runtime mirror of one service (M14-3). It is the same fact about a machine the definition read is,
 * so it reuses {@link Action#READ_AGENTS}; a service this tenant does not own has no mirror to return.
 */
public final class GetServiceRuntimeUseCase {

    public static final Action ACTION = Action.READ_AGENTS;

    private final ServiceRuntimeStore runtimes;

    public GetServiceRuntimeUseCase(ServiceRuntimeStore runtimes) {
        this.runtimes = runtimes;
    }

    public ServiceRuntime get(Principal caller, TenantId tenant, UUID serviceId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return runtimes.find(tenant, serviceId).orElse(null);
    }
}
