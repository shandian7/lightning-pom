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

import com.lightningpom.asset.core.docker.DockerRegistryHosts;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Records one private registry and seals its credential.
 *
 * <p>Owners only: the row is a credential, and the operator who may pull with it is not necessarily the
 * operator who may add one. The secret never enters the chain or the answer - the detail names the host and
 * the username, which are what an operator reads to tell two rows apart.
 */
public final class CreateDockerRegistryUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER_REGISTRY;

    public static final String VERB = "docker.registry.create";

    private final DockerRegistryStore registries;
    private final DockerRegistryCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateDockerRegistryUseCase(
            DockerRegistryStore registries, DockerRegistryCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.registries = registries;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public DockerRegistry create(
            Principal caller, TenantId tenant, String host, String username, String secret, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        String normalized = DockerRegistryHosts.require(host);
        if (username == null || username.isBlank() || username.length() > 128) {
            throw new IllegalArgumentException("a registry username is required and at most 128 characters");
        }
        DockerRegistryCredentials credentials = new DockerRegistryCredentials(username.trim(), secret);

        DockerRegistry registry = new DockerRegistry(
                UUID.randomUUID(),
                tenant,
                normalized,
                credentials.username(),
                cipher.seal(credentials),
                caller.id(),
                now);
        registries.create(registry);

        String detail = AuditDetails.of("host", normalized, "username", credentials.username());
        unitOfWork.run(() -> audit.append(
                AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.REGISTRY + normalized, detail, now)));
        return registry;
    }
}
