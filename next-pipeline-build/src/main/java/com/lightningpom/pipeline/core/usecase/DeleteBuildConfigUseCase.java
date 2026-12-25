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
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.time.Instant;
import java.util.UUID;

/** Forgets one build configuration. The audit line names the name, which is what the history quotes back. */
public final class DeleteBuildConfigUseCase {

    public static final Action ACTION = Action.MANAGE_BUILDS;

    public static final String VERB = "build.config.delete";

    private final BuildConfigStore configs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteBuildConfigUseCase(BuildConfigStore configs, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.configs = configs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public void delete(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildConfig config = configs.find(tenant, id)
                .orElseThrow(
                        () -> new BuildConfigNotFoundException("no build configuration " + id + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        if (!configs.delete(tenant, id)) {
            throw new BuildConfigNotFoundException("no build configuration " + id + " in this tenant");
        }

        String detail = AuditDetails.of("name", config.name(), "branch", config.branch());
        unitOfWork.run(() ->
                audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.CONFIG + config.id(), detail, now)));
    }
}
