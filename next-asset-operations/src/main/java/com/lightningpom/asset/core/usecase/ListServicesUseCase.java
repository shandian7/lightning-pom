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
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;

/** Lists the tenant's service definitions. Reading a service is reading a fact about a machine: READ_AGENTS. */
public final class ListServicesUseCase {

    public static final Action ACTION = Action.READ_AGENTS;

    private final ServiceDefinitionStore definitions;

    public ListServicesUseCase(ServiceDefinitionStore definitions) {
        this.definitions = definitions;
    }

    public PageResult<ServiceDefinition> page(Principal caller, TenantId tenant, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.AGENT, tenant);
        return definitions.page(tenant, scope, caller.id(), request);
    }
}
