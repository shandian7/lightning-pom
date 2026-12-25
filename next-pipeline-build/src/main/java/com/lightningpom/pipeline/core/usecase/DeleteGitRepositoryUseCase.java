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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.time.Instant;
import java.util.UUID;

/**
 * Forgets one repository row. Owners only, for the same reason the create is: the row is a credential, and
 * a build configuration that names it stops being runnable. The audit line names the url so the chain
 * answers "what did this tenant stop being able to clone" without ever holding the secret.
 *
 * <p>Delete and event commit together, in one unit of work, for the reason the create states: both sides are
 * local database writes, so a bookkeeping failure must not leave a half-deleted story behind - either the
 * row is gone and the chain says who removed it, or neither happened.
 */
public final class DeleteGitRepositoryUseCase {

    public static final Action ACTION = Action.MANAGE_BUILD_REPOSITORY;

    public static final String VERB = "build.repository.delete";

    private final GitRepositoryStore repositories;
    private final BuildConfigStore configs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    /**
     * The config store is a required collaborator: a repository a configuration still names must
     * not disappear from under it, and the answer to that situation is this use case's conflict, not a
     * dangling reference.
     */
    public DeleteGitRepositoryUseCase(
            GitRepositoryStore repositories, BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.repositories = repositories;
        this.configs = configs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public void delete(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        GitRepository repository = repositories
                .find(tenant, id)
                .orElseThrow(() -> new GitRepositoryNotFoundException("no repository " + id + " in this tenant"));
        if (!configs.listByRepository(tenant, id).isEmpty()) {
            throw new BuildRepositoryInUseException(
                    "a build configuration still points at this repository; delete or re-point it first");
        }

        String detail = AuditDetails.of(
                "kind",
                repository.kind().name(),
                "url",
                repository.displayUrl(),
                "username",
                repository.displayUsername());
        unitOfWork.run(() -> {
            RoleBasedAuthorizer.requireRow(
                    caller, ACTION, ResourceType.GIT_REPOSITORY, tenant, repository.id(), repository.createdBy());
            if (!repositories.delete(tenant, id)) {
                throw new GitRepositoryNotFoundException("no repository " + id + " in this tenant");
            }
            audit.append(AuditEvent.of(
                    tenant, caller.id(), VERB, AuditTargets.REPOSITORY + repository.displayUrl(), detail, now));
            return null;
        });
    }
}
