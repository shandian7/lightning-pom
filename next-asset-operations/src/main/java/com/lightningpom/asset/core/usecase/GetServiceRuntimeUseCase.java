/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import java.util.UUID;

/**
 * Reads the runtime mirror of one service. It is the same fact about a machine the definition read is,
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
