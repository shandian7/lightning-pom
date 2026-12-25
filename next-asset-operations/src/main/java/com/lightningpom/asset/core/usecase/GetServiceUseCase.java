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

import com.lightningpom.asset.core.service.ServiceDefinition;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.asset.core.service.ServiceNotFoundException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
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
