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
package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/** Forgets one registry. Owners only, for the same reason creating one is. */
public final class DeleteDockerRegistryUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER_REGISTRY;

    public static final String VERB = "docker.registry.delete";

    private final DockerRegistryStore registries;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteDockerRegistryUseCase(DockerRegistryStore registries, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.registries = registries;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public void delete(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        DockerRegistry registry = registries
                .find(tenant, id)
                .orElseThrow(() -> new DockerRegistryNotFoundException("no such registry in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.DOCKER_REGISTRY, tenant, registry.id(), registry.createdBy());
        if (!registries.delete(tenant, id)) {
            throw new DockerRegistryNotFoundException("no such registry in this tenant");
        }

        String detail = AuditDetails.of("host", registry.host());
        unitOfWork.run(() -> audit.append(
                AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.REGISTRY + registry.host(), detail, now)));
    }
}
