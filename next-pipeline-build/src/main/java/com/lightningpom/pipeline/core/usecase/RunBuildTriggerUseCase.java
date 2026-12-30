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

import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildTrigger;
import com.lightningpom.core.build.BuildTriggerStore;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildTriggerForbiddenException;
import com.lightningpom.pipeline.core.build.BuildTriggerRejectedException;
import com.lightningpom.pipeline.core.build.BuildTriggerThrottledException;
import com.lightningpom.pipeline.core.build.BuildTriggerTokens;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * The public door a CI job uses (P2#17): {@code Authorization: Bearer bt_…}, no session, no CSRF.
 *
 * <p>The token is an address, not a permission. Every call re-reads the <em>creator's current</em> rights, so
 * revoking a person closes every door they opened; a suspended tenant is refused before anything runs. The
 * rate-limit claim is one conditional update, so two instances cannot spend the same window.
 *
 * <p>The run itself is {@link StartBuildRunUseCase#startFromTrigger}, which records {@code build.run} with actor
 * {@code build-trigger:<id>} - the same shape the HMAC hook and the cron already use. No new audit verb, and the
 * token never reaches the chain.
 */
public final class RunBuildTriggerUseCase {

    /** The actor spelling a chain reader filters by; the trigger row id follows it. */
    public static final String ACTOR_PREFIX = StartBuildRunUseCase.TRIGGER_ACTOR_PREFIX;

    private final BuildTriggerStore triggers;
    private final PermissionResolver permissions;
    private final UserStore users;
    private final TenantStore tenants;
    private final StartBuildRunUseCase runs;

    public RunBuildTriggerUseCase(
            BuildTriggerStore triggers,
            PermissionResolver permissions,
            UserStore users,
            TenantStore tenants,
            StartBuildRunUseCase runs) {
        this.triggers = triggers;
        this.permissions = permissions;
        this.users = users;
        this.tenants = tenants;
        this.runs = runs;
    }

    public BuildRun run(String token, Instant now) {
        BuildTrigger trigger = resolveTrigger(token, now);
        PermissionSnapshot snapshot = requireCreatorRights(trigger);
        if (!triggers.claim(BuildTriggerTokens.digest(token), now)) {
            throw new BuildTriggerThrottledException(
                    "wait " + trigger.minIntervalSeconds() + " seconds between uses of this trigger");
        }

        // The start's own row-scope check reads the request-scoped snapshot; this door has no request, so it
        // binds the owner's for exactly that half. ScopedValue ends the binding here, even on an exception,
        // with no restore step that could leave a stale snapshot on the pooled request thread.
        return PermissionContext.callWith(
                snapshot, () -> runs.startFromTrigger(trigger.tenant(), trigger.configId(), trigger.id(), now));
    }

    private BuildTrigger resolveTrigger(String token, Instant now) {
        if (!BuildTriggerTokens.looksLikeToken(token)) {
            throw new BuildTriggerRejectedException("the token is not valid");
        }
        BuildTrigger trigger = triggers.findByTokenHash(BuildTriggerTokens.digest(token))
                .orElseThrow(() -> new BuildTriggerRejectedException("the token is not valid"));
        if (trigger.stateAt(now) == BuildTrigger.TriggerState.REVOKED) {
            throw new BuildTriggerRejectedException("the token is not valid");
        }
        if (trigger.stateAt(now) == BuildTrigger.TriggerState.EXPIRED) {
            throw new BuildTriggerRejectedException("the token is not valid");
        }
        if (tenants.statusOf(trigger.tenant()) == TenantStatus.SUSPENDED) {
            throw new BuildTriggerForbiddenException("this tenant is suspended");
        }
        return trigger;
    }

    private PermissionSnapshot requireCreatorRights(BuildTrigger trigger) {
        PermissionSnapshot snapshot = permissions.resolve(trigger.tenant(), trigger.createdBy());
        Set<Role> roles;
        try {
            roles = users.rolesOf(UUID.fromString(trigger.createdBy()), trigger.tenant());
        } catch (IllegalArgumentException unresolvable) {
            // A creator id that is no longer a UUID is the same answer as a deleted account: no rights.
            roles = Set.of();
        }
        if (snapshot == null || !snapshot.allows(Action.MANAGE_BUILDS) || roles.isEmpty()) {
            throw new BuildTriggerForbiddenException("the trigger's creator may no longer start builds");
        }
        return snapshot;
    }
}
