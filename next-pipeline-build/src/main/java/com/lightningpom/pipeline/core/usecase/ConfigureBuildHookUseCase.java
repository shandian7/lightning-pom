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
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.time.Instant;
import java.util.UUID;

/**
 * Sets or clears the webhook door of one configuration.
 *
 * <p>The secret is sealed here, at the boundary, and never returns: the row is the only place it lives after
 * this call, and the audit event names the configuration rather than the secret. Setting a new secret on a
 * configuration that already has one is rotation - the same method, the same row.
 */
public final class ConfigureBuildHookUseCase {

    public static final Action ACTION = Action.MANAGE_BUILDS;

    public static final String SET_VERB = "build.hook.set";

    public static final String CLEAR_VERB = "build.hook.clear";

    public static final int MIN_SECRET_CHARS = 16;
    public static final int MAX_SECRET_CHARS = 256;

    private final BuildConfigStore configs;
    private final BuildHookStore hooks;
    private final BuildHookCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ConfigureBuildHookUseCase(
            BuildConfigStore configs,
            BuildHookStore hooks,
            BuildHookCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.configs = configs;
        this.hooks = hooks;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public void set(Principal caller, TenantId tenant, UUID configId, String secret, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildConfig config = config(tenant, configId);
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        if (secret == null || secret.length() < MIN_SECRET_CHARS || secret.length() > MAX_SECRET_CHARS) {
            throw new IllegalArgumentException("a hook secret is " + MIN_SECRET_CHARS + " to " + MAX_SECRET_CHARS
                    + " characters, got " + (secret == null ? "nothing" : secret.length()));
        }
        hooks.save(new BuildHook(tenant, configId, cipher.seal(secret), now, caller.id()));
        String detail = AuditDetails.of("name", config.name());
        unitOfWork.run(() -> audit.append(
                AuditEvent.of(tenant, caller.id(), SET_VERB, AuditTargets.CONFIG + configId, detail, now)));
    }

    public void clear(Principal caller, TenantId tenant, UUID configId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildConfig config = config(tenant, configId);
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        hooks.delete(tenant, configId);
        String detail = AuditDetails.of("name", config.name());
        unitOfWork.run(() -> audit.append(
                AuditEvent.of(tenant, caller.id(), CLEAR_VERB, AuditTargets.CONFIG + configId, detail, now)));
    }

    private BuildConfig config(TenantId tenant, UUID configId) {
        return configs.find(tenant, configId)
                .orElseThrow(() ->
                        new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
    }
}
