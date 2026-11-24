package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.service.ServiceDefinition;
import com.lightningpom.core.service.ServiceDefinitionStore;
import com.lightningpom.core.service.ServiceNotFoundException;
import java.util.UUID;

/** Reads one service definition. The answer never carries the sealed environment. */
public final class GetServiceUseCase {

    public static final Action ACTION = Action.READ_AGENTS;

    private final ServiceDefinitionStore definitions;

    public GetServiceUseCase(ServiceDefinitionStore definitions) {
        this.definitions = definitions;
    }

    public ServiceDefinition get(Principal caller, TenantId tenant, UUID id) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return definitions.find(tenant, id).orElseThrow(() -> new ServiceNotFoundException("no such service"));
    }
}
