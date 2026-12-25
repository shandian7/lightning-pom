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

import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildTrigger;
import com.lightningpom.core.build.BuildTriggerStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildTriggerTokens;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Mints one bearer-token door into a build configuration (P2#17). The plaintext token exists exactly once, in
 * the answer to this call; the row keeps the digest. The right to open the door is the right to manage the
 * build config, and the row scope check is the config's own - a trigger can never reach a config the caller
 * could not start by hand.
 */
public final class CreateBuildTriggerUseCase {

    public static final Action ACTION = Action.MANAGE_BUILDS;
    private static final int DEFAULT_MIN_INTERVAL_SECONDS = 60;

    private final BuildConfigStore configs;
    private final BuildTriggerStore triggers;

    public CreateBuildTriggerUseCase(BuildConfigStore configs, BuildTriggerStore triggers) {
        this.configs = configs;
        this.triggers = triggers;
    }

    public Created create(
            Principal caller,
            UUID configId,
            String name,
            Integer minIntervalSeconds,
            Long expiresInSeconds,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, caller.tenant());
        BuildConfig config = configs.find(caller.tenant(), configId)
                .orElseThrow(
                        () -> new BuildConfigNotFoundException("no build config " + configId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.BUILD_CONFIG, config.id(), config.createdBy());

        Instant expiresAt = now.plus(Duration.ofSeconds(
                expiresInSeconds == null ? Duration.ofDays(30).toSeconds() : expiresInSeconds));
        String token = BuildTriggerTokens.mint();
        BuildTrigger trigger = new BuildTrigger(
                UUID.randomUUID(),
                caller.tenant(),
                configId,
                name,
                BuildTriggerTokens.digest(token),
                BuildTriggerTokens.prefix(token),
                minIntervalSeconds == null ? DEFAULT_MIN_INTERVAL_SECONDS : minIntervalSeconds,
                expiresAt,
                null,
                null,
                now,
                caller.id());
        triggers.create(trigger);
        return new Created(trigger, token);
    }

    /** The one time the plaintext exists outside the caller's own CI configuration. */
    public record Created(BuildTrigger trigger, String token) {}
}
